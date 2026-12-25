// rcs bridge: talks to Google Messages through libgm and to the Android app
// through JSON lines on stdin/stdout. Licensed AGPL-3.0 because it links libgm.
package main

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/google/uuid"
	"github.com/rs/zerolog"
	"go.mau.fi/util/exhttp"

	"go.mau.fi/mautrix-gmessages/pkg/libgm"
	"go.mau.fi/mautrix-gmessages/pkg/libgm/events"
	"go.mau.fi/mautrix-gmessages/pkg/libgm/gmproto"
)

type obj map[string]any

type command struct {
	Op    string   `json:"op"`
	Conv  string   `json:"conv"`
	Text  string   `json:"text"`
	LanIP string   `json:"lan_ip"`
	ID    string   `json:"id"`
	IPs   []string `json:"ips"`
	Sync  bool     `json:"sync"`

	CursorID string `json:"cursor_id"`
	CursorTS int64  `json:"cursor_ts"`

	Count   int64  `json:"count"`
	Tag     string `json:"tag"`
	MediaID string `json:"media_id"`
	Key     []byte `json:"key"`
	Path    string `json:"path"`
	Sim     string `json:"sim"`
	Mime    string `json:"mime"`
	Name    string `json:"name"`

	On       bool `json:"on"`
	ForceRCS bool `json:"force_rcs"`

	ReplyTo string `json:"reply_to"` // the message this one answers

	Numbers []string `json:"numbers"`
	Action  string   `json:"action"`

	// Google Account pairing. Secrets: never log these.
	Cookies map[string]string `json:"cookies"`
	Token   string            `json:"token"`
}

type bridge struct {
	outLock sync.Mutex
	path    string

	lock   sync.Mutex // guards cli, auth, cancel
	cli    *libgm.Client
	auth   *libgm.AuthData
	cancel context.CancelFunc
	pairNo atomic.Int64

	connecting atomic.Bool  // one connect at a time
	pairedAt   atomic.Int64 // unix seconds; reconnecting right after pairing can undo it

	saveLock sync.Mutex
	unsaved  atomic.Pointer[libgm.AuthData] // half-finished Google pairing, must not reach the disk

	dataLock sync.Mutex
	convs    map[string]*gmproto.Conversation
	sims     []*gmproto.SIMCard

	dnsLock sync.Mutex
	dnsWait map[string]chan []string

	qr qrPage
}

func (b *bridge) emit(o obj) {
	data, err := json.Marshal(o)
	if err != nil {
		return
	}
	b.outLock.Lock()
	defer b.outLock.Unlock()
	_, _ = os.Stdout.Write(append(data, '\n'))
}

func (b *bridge) log(format string, args ...any) {
	b.emit(obj{"ev": "log", "msg": fmt.Sprintf(format, args...)})
}

func (b *bridge) state(state string, err error) {
	o := obj{"ev": "state", "state": state}
	if err != nil {
		o["error"] = err.Error()
	}
	b.emit(o)
}

// --- networking: Go can't read Android's DNS settings, so lookups go to the app.

func (b *bridge) lookup(ctx context.Context, host string) ([]string, error) {
	if net.ParseIP(host) != nil {
		return []string{host}, nil
	}
	id := uuid.NewString()
	ch := make(chan []string, 1)
	b.dnsLock.Lock()
	b.dnsWait[id] = ch
	b.dnsLock.Unlock()
	defer func() {
		b.dnsLock.Lock()
		delete(b.dnsWait, id)
		b.dnsLock.Unlock()
	}()
	b.emit(obj{"ev": "dns", "id": id, "host": host})
	select {
	case ips := <-ch:
		if len(ips) == 0 {
			return nil, fmt.Errorf("could not look up %s", host)
		}
		return ips, nil
	case <-time.After(10 * time.Second):
		return nil, fmt.Errorf("looking up %s timed out", host)
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

func (b *bridge) dial(ctx context.Context, network, addr string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return nil, err
	}
	ips, err := b.lookup(ctx, host)
	if err != nil {
		return nil, err
	}
	d := net.Dialer{Timeout: 7 * time.Second, KeepAlive: 30 * time.Second}
	var last error
	for _, ip := range ips {
		conn, err := d.DialContext(ctx, network, net.JoinHostPort(ip, port))
		if err == nil {
			return conn, nil
		}
		last = err
	}
	return nil, last
}

// --- session storage

func (b *bridge) save(ad *libgm.AuthData) {
	if b.unsaved.Load() == ad {
		return
	}
	b.saveLock.Lock()
	defer b.saveLock.Unlock()
	data, err := json.Marshal(ad)
	if err == nil {
		tmp := b.path + ".tmp"
		if err = os.WriteFile(tmp, data, 0o600); err == nil {
			err = os.Rename(tmp, b.path)
		}
	}
	if err != nil {
		b.log("could not save session: %v", err)
	}
}

func (b *bridge) load() error {
	data, err := os.ReadFile(b.path)
	if err != nil {
		return err
	}
	ad := libgm.NewAuthData()
	if err = json.Unmarshal(data, ad); err != nil {
		return err
	}
	b.auth = ad
	return nil
}

// replaceClient drops the current client and builds a new one. Needs b.lock.
func (b *bridge) replaceClient(ad *libgm.AuthData) *libgm.Client {
	b.dropClient()
	b.auth = ad
	settings := exhttp.SensibleClientSettings.WithDial(b.dial)
	cli := libgm.NewClient(ad, nil, zerolog.Nop(), settings)
	cli.SetEventHandler(func(evt any) { b.onEvent(ad, evt) })
	b.cli = cli
	return cli
}

func (b *bridge) dropClient() {
	if b.cancel != nil {
		b.cancel()
		b.cancel = nil
	}
	if b.cli != nil {
		b.cli.SetEventHandler(nil)
		b.cli.Disconnect()
		b.cli = nil
	}
}

func (b *bridge) client() (*libgm.Client, error) {
	b.lock.Lock()
	defer b.lock.Unlock()
	if b.cli == nil || !b.cli.IsLoggedIn() {
		return nil, errors.New("not connected")
	}
	return b.cli, nil
}

func isUnpaired(err error) bool {
	return errors.Is(err, events.ErrRequestedEntityNotFound) ||
		errors.Is(err, events.ErrInvalidCredentials) ||
		errors.Is(err, libgm.ErrPairingKeysRejected) ||
		errors.Is(err, libgm.ErrPairingPermissionDenied)
}

// onEvent runs on libgm's own goroutine and must not block on requests.
func (b *bridge) onEvent(ad *libgm.AuthData, raw any) {
	switch evt := raw.(type) {
	case *events.PairSuccessful:
		b.pairNo.Add(1) // stops the QR refresh loop
		b.qr.stop()
		b.pairedAt.Store(time.Now().Unix())
		b.save(ad)
		b.state("paired", nil)
		go b.waitConnected(true)
	case *events.AuthTokenRefreshed, *events.CookiesUpdated:
		if ad.Browser != nil {
			b.save(ad)
		}
	case *events.GaiaLoggedOut:
		b.state("unpaired", errors.New("Google signed this app out, pair again"))
	case *gmproto.RevokePairData:
		b.state("unpaired", errors.New("Google Messages removed this pairing"))
	case *events.ListenFatalError:
		if isUnpaired(evt.Error) {
			b.state("unpaired", evt.Error)
		} else {
			b.state("error", evt.Error)
		}
	case *events.ListenTemporaryError:
		b.state("retrying", evt.Error)
	case *events.ListenRecovered:
		b.state("connected", nil)
	case *events.PhoneNotResponding:
		b.state("phone_silent", nil)
	case *events.PhoneRespondingAgain:
		b.state("connected", nil)
	case *events.PingFailed:
		if isUnpaired(evt.Error) {
			b.state("unpaired", evt.Error)
		} else {
			b.log("ping failed: %v", evt.Error)
		}
	case *gmproto.Settings:
		b.dataLock.Lock()
		if len(evt.GetSIMCards()) > 0 {
			b.sims = evt.GetSIMCards()
		}
		b.dataLock.Unlock()
		for i, sim := range evt.GetSIMCards() {
			b.log("SIM %d: number = %d, name = %s, RCS enabled = %v", i+1, sim.GetSIMData().GetSIMPayload().GetSIMNumber(),
				sim.GetSIMData().GetCarrierName(), sim.GetRCSChats().GetEnabled())
		}
		if len(evt.GetSIMCards()) > 0 {
			b.emit(obj{"ev": "sims", "list": simsJSON(evt.GetSIMCards())})
		}
		if rcs := evt.GetRCSSettings(); rcs != nil {
			b.emit(obj{"ev": "rcs_settings", "receipts": rcs.GetSendReadReceipts(), "typing": rcs.GetShowTypingIndicators()})
		}
	case *gmproto.TypingData:
		b.emit(obj{"ev": "typing", "conv": evt.GetConversationID(), "on": evt.GetType() == gmproto.TypingTypes_STARTED_TYPING})
	case *gmproto.Conversation:
		b.remember(evt)
		b.emit(obj{"ev": "conv", "conv": convJSON(evt)})
	case *libgm.WrappedMessage:
		o := b.namedMsgJSON(evt.Message)
		o["ev"] = "msg"
		o["old"] = evt.IsOld
		o["name"], o["group"] = b.convName(evt.GetConversationID())
		b.emit(o)
	case *gmproto.UserAlertEvent:
		b.log("phone alert: %s", evt.GetAlertType())
	}
}

func (b *bridge) remember(c *gmproto.Conversation) {
	b.dataLock.Lock()
	b.convs[c.GetConversationID()] = c
	b.dataLock.Unlock()
}

// namedMsgJSON fills in the sender from the chat's people when the message doesn't say.
func (b *bridge) namedMsgJSON(m *gmproto.Message) obj {
	o := msgJSON(m)
	if to := m.GetReplyMessage().GetMessageID(); to != "" {
		o["reply_to"] = to
	}
	b.dataLock.Lock()
	if findSIM(b.sims, m.GetParticipantID()) != nil {
		o["sim"] = m.GetParticipantID() // our own message, and the SIM it really went out with
	}
	o["reactions"] = reactionsJSON(m, b.convs[m.GetConversationID()].GetDefaultOutgoingID())
	b.dataLock.Unlock()
	if o["sender"] == "" {
		b.dataLock.Lock()
		o["sender"] = participantName(b.convs[m.GetConversationID()], m.GetParticipantID())
		b.dataLock.Unlock()
	}
	return o
}

func participantName(c *gmproto.Conversation, id string) string {
	for _, p := range c.GetParticipants() {
		if id != "" && p.GetID().GetParticipantID() == id {
			if p.GetFullName() != "" {
				return p.GetFullName()
			}
			return p.GetFormattedNumber()
		}
	}
	return ""
}

func (b *bridge) convName(id string) (string, bool) {
	b.dataLock.Lock()
	defer b.dataLock.Unlock()
	c := b.convs[id]
	return c.GetName(), c.GetIsGroupChat()
}

func (b *bridge) waitConnected(sync bool) {
	for i := 0; i < 100; i++ {
		time.Sleep(200 * time.Millisecond)
		if cli, err := b.client(); err == nil && cli.IsConnected() {
			b.state("connected", nil)
			if sync {
				if err = b.listConvs(cli, 25); err != nil {
					b.log("sync failed: %v", err)
				}
			}
			return
		}
	}
	b.state("error", errors.New("no connection after 20 seconds"))
}

// --- commands

func (b *bridge) pair(lanIP string) error {
	b.lock.Lock()
	cli := b.replaceClient(libgm.NewAuthData())
	ctx, cancel := context.WithCancel(context.Background())
	b.cancel = cancel
	b.lock.Unlock()
	mine := b.pairNo.Add(1)

	b.state("pairing", nil)
	if err := cli.FetchConfig(ctx); err != nil {
		return err
	}
	data, err := cli.StartLogin(ctx)
	if err != nil {
		return err
	}
	page := ""
	if lanIP != "" {
		if page, err = b.qr.start(lanIP); err != nil {
			b.log("QR web page unavailable: %v", err)
		}
	}
	for attempt := 0; attempt < 12; attempt++ {
		if b.pairNo.Load() != mine {
			return nil
		}
		png, err := renderQR(data)
		if err != nil {
			return err
		}
		b.qr.set(png)
		b.emit(obj{"ev": "qr", "png": base64.StdEncoding.EncodeToString(png), "page": page})
		for i := 0; i < 50; i++ { // new code every 25 seconds, before the old one expires
			time.Sleep(500 * time.Millisecond)
			if b.pairNo.Load() != mine {
				return nil
			}
		}
		if data, err = cli.RefreshPhoneRelay(); err != nil {
			if b.pairNo.Load() != mine {
				return nil
			}
			b.qr.stop()
			return err
		}
	}
	b.qr.stop()
	b.lock.Lock()
	if b.pairNo.Load() == mine {
		b.dropClient()
	}
	b.lock.Unlock()
	return errors.New("the code was not scanned within 5 minutes")
}

// pairGoogle pairs through the Google Account: the phone asks for the emoji we show.
func (b *bridge) pairGoogle(cookies map[string]string, rawToken string) error {
	for _, name := range libgm.RequiredCookies {
		if cookies[name] == "" {
			return errors.New("the Google sign-in was incomplete, try again")
		}
	}
	token, err := libgm.ParseBotGuardToken(rawToken)
	if err != nil {
		return err
	}
	ad := libgm.NewAuthData()
	ad.SetCookies(cookies)
	b.unsaved.Store(ad)
	mine := b.pairNo.Add(1)
	b.qr.stop()
	b.lock.Lock()
	cli := b.replaceClient(ad)
	ctx, cancel := context.WithCancel(context.Background())
	b.cancel = cancel
	b.lock.Unlock()

	b.state("pairing", nil)
	if err = b.finishGooglePairing(ctx, cli, token); err != nil {
		b.lock.Lock()
		defer b.lock.Unlock()
		if b.pairNo.Load() != mine {
			return nil // a newer attempt took over
		}
		b.dropClient()
		b.auth = nil
		return err
	}
	b.unsaved.CompareAndSwap(ad, nil)
	b.save(ad)
	b.state("paired", nil)
	time.Sleep(2 * time.Second) // the phone needs a moment to store the pairing
	return b.connect(true)
}

func (b *bridge) finishGooglePairing(ctx context.Context, cli *libgm.Client, token *libgm.BotGuardToken) error {
	if err := cli.FetchConfig(ctx); err != nil {
		return err
	}
	emoji, session, err := cli.StartGaiaPairing(ctx, ctx, token)
	if err != nil {
		return err
	}
	b.emit(obj{"ev": "emoji", "emoji": emoji})
	_, err = cli.FinishGaiaPairing(ctx, session)
	return err
}

func (b *bridge) connect(sync bool) error {
	if time.Now().Unix()-b.pairedAt.Load() < 10 {
		return nil // the pairing flow is already connecting
	}
	if !b.connecting.CompareAndSwap(false, true) {
		return nil
	}
	defer b.connecting.Store(false)
	b.lock.Lock()
	if b.cli != nil && b.cli.IsLoggedIn() && b.cli.IsConnected() {
		cli := b.cli
		b.lock.Unlock()
		b.state("connected", nil)
		if sync {
			return b.listConvs(cli, 25)
		}
		return nil
	}
	if b.auth == nil || b.auth.Browser == nil {
		if err := b.load(); err != nil {
			b.lock.Unlock()
			b.state("unpaired", nil)
			return nil
		}
	}
	cli := b.replaceClient(b.auth)
	ctx, cancel := context.WithCancel(context.Background())
	b.cancel = cancel
	b.lock.Unlock()

	b.state("connecting", nil)
	if err := cli.Connect(ctx); err != nil {
		if isUnpaired(err) {
			b.state("unpaired", err)
			return nil
		}
		return err
	}
	b.waitConnected(sync)
	return nil
}

func (b *bridge) listConvs(cli *libgm.Client, count int64) error {
	ctx, cancel := context.WithTimeout(context.Background(), 70*time.Second)
	defer cancel()
	resp, err := cli.ListConversations(ctx, &gmproto.ListConversationsRequest{
		Count: count, Folder: gmproto.ListConversationsRequest_INBOX,
	})
	if err != nil {
		return err
	}
	list := make([]obj, 0, len(resp.GetConversations()))
	for _, c := range resp.GetConversations() {
		b.remember(c)
		list = append(list, convJSON(c))
	}
	b.emit(obj{"ev": "convs", "list": list})
	return nil
}

// listAllConvs walks the whole inbox a page at a time, so old chats can be matched too.
func (b *bridge) listAllConvs() error {
	cli, err := b.client()
	if err != nil {
		return err
	}
	var cursor *gmproto.Cursor
	for page := 0; page < 100; page++ {
		ctx, cancel := context.WithTimeout(context.Background(), 70*time.Second)
		resp, err := cli.ListConversations(ctx, &gmproto.ListConversationsRequest{
			Count: 100, Folder: gmproto.ListConversationsRequest_INBOX, Cursor: cursor,
		})
		cancel()
		if err != nil {
			return err
		}
		list := make([]obj, 0, len(resp.GetConversations()))
		for _, c := range resp.GetConversations() {
			b.remember(c)
			list = append(list, convJSON(c))
		}
		b.emit(obj{"ev": "convs_page", "list": list})
		next := resp.GetCursor()
		if len(list) == 0 || next.GetLastItemID() == "" || next.GetLastItemID() == cursor.GetLastItemID() {
			break
		}
		cursor = next
	}
	return nil
}

// messages loads the newest page, or the page before the given cursor. The tag comes back with the answer.
func (b *bridge) messages(c command) error {
	cli, err := b.client()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 70*time.Second)
	defer cancel()
	var cursor *gmproto.Cursor
	if c.CursorID != "" {
		cursor = &gmproto.Cursor{LastItemID: c.CursorID, LastItemTimestamp: c.CursorTS}
	}
	resp, err := cli.FetchMessages(ctx, c.Conv, max(c.Count, 1), cursor)
	if err != nil {
		return err
	}
	list := make([]obj, 0, len(resp.GetMessages()))
	for _, m := range resp.GetMessages() {
		list = append(list, b.namedMsgJSON(m))
	}
	b.emit(obj{
		"ev": "msgs", "conv": c.Conv, "list": list, "tag": c.Tag,
		"next_id": resp.GetCursor().GetLastItemID(), "next_ts": resp.GetCursor().GetLastItemTimestamp(),
	})
	return nil
}

// saveMedia downloads and decrypts one attachment to a file. The file only appears once it is complete.
func (b *bridge) saveMedia(mediaID string, key []byte, path string) (size int64, mime string, err error) {
	cli, err := b.client()
	if err != nil {
		return 0, "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	defer cancel()
	stream, _, err := cli.DownloadMedia(ctx, mediaID, key)
	if err != nil {
		return 0, "", err
	}
	defer stream.Close()
	return writeWhole(stream, path)
}

func writeWhole(stream io.Reader, path string) (size int64, mime string, err error) {
	tmp := path + ".tmp"
	file, err := os.OpenFile(tmp, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return 0, "", err
	}
	defer os.Remove(tmp) // does nothing after the rename
	buffered := bufio.NewReaderSize(stream, 64*1024)
	head, _ := buffered.Peek(512)
	mime = http.DetectContentType(head)
	size, err = io.Copy(file, buffered)
	if err == nil {
		err = file.Sync()
	}
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err == nil && size == 0 {
		err = errors.New("the file was empty")
	}
	if err != nil {
		return 0, "", err
	}
	return size, mime, os.Rename(tmp, path)
}

// markRead clears the unread state in Google Messages up to the given message.
func (b *bridge) markRead(conv, id string) error {
	cli, err := b.client()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	return cli.MarkRead(ctx, conv, id)
}

// setTyping tells an RCS chat that the user is typing, or no longer is.
func (b *bridge) setTyping(c command) error {
	cli, err := b.client()
	if err != nil {
		return err
	}
	b.dataLock.Lock()
	conv, sims := b.convs[c.Conv], b.sims
	b.dataLock.Unlock()
	if conv.GetType() != gmproto.ConversationType_RCS {
		return nil
	}
	sim := simFor(conv, sims)
	if chosen := findSIM(sims, c.Sim); chosen != nil {
		sim = chosen.GetSIMData().GetSIMPayload()
	}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	return cli.SetTyping(ctx, c.Conv, c.On, sim)
}

// simsJSON holds the user's own numbers. Never log it.
func simsJSON(sims []*gmproto.SIMCard) []obj {
	list := []obj{}
	for _, s := range sims {
		if id := s.GetSIMParticipant().GetID(); id != "" {
			list = append(list, obj{
				"id": id, "number": s.GetSIMData().GetSIMPayload().GetSIMNumber(), "name": s.GetSIMData().GetCarrierName(),
				"phone": s.GetSIMData().GetFormattedPhoneNumber(), "rcs": s.GetRCSChats().GetEnabled(),
			})
		}
	}
	return list
}

func findSIM(sims []*gmproto.SIMCard, id string) *gmproto.SIMCard {
	for _, s := range sims {
		if id != "" && s.GetSIMParticipant().GetID() == id {
			return s
		}
	}
	return nil
}

var errNoSIM = errors.New("Google Messages doesn't have that SIM right now")

// waitForSIM returns the SIM the user chose. The list of SIMs can arrive a moment after connecting.
func (b *bridge) waitForSIM(id string) (*gmproto.SIMCard, error) {
	for i := 0; ; i++ {
		b.dataLock.Lock()
		sims := b.sims
		b.dataLock.Unlock()
		if sim := findSIM(sims, id); sim != nil {
			return sim, nil
		}
		if len(sims) > 0 || i >= 40 {
			return nil, errNoSIM
		}
		time.Sleep(250 * time.Millisecond)
	}
}

func simFor(c *gmproto.Conversation, sims []*gmproto.SIMCard) *gmproto.SIMPayload {
	for _, s := range sims {
		if s.GetSIMParticipant().GetID() == c.GetDefaultOutgoingID() {
			return s.GetSIMData().GetSIMPayload()
		}
	}
	return c.GetSimCard().GetSIMData().GetSIMPayload()
}

func reactionsJSON(m *gmproto.Message, me string) []obj {
	list := []obj{}
	for _, r := range m.GetReactions() {
		if r.GetData().GetUnicode() == "" || len(r.GetParticipantIDs()) == 0 {
			continue
		}
		mine := me != "" && slices.Contains(r.GetParticipantIDs(), me)
		list = append(list, obj{"emoji": r.GetData().GetUnicode(), "count": len(r.GetParticipantIDs()), "mine": mine})
	}
	return list
}

// react adds, replaces or removes our reaction. The changed message comes back as a normal update.
func (b *bridge) react(cmd command) error {
	cli, err := b.client()
	if err != nil {
		return err
	}
	b.dataLock.Lock()
	sim := simFor(b.convs[cmd.Conv], b.sims)
	b.dataLock.Unlock()
	action := gmproto.SendReactionRequest_ADD
	switch cmd.Action {
	case "remove":
		action = gmproto.SendReactionRequest_REMOVE
	case "switch":
		action = gmproto.SendReactionRequest_SWITCH
	}
	ctx, cancel := context.WithTimeout(context.Background(), 70*time.Second)
	defer cancel()
	resp, err := cli.SendReaction(ctx, &gmproto.SendReactionRequest{
		MessageID: cmd.ID, ReactionData: gmproto.MakeReactionData(cmd.Text), Action: action, SIMPayload: sim,
	})
	if err == nil && !resp.GetSuccess() {
		err = errors.New("Google Messages refused the reaction")
	}
	return err
}

// startChat finds the chat with these people, or has Google Messages make one. Nothing is sent to them.
func (b *bridge) startChat(numbers []string) (*gmproto.Conversation, error) {
	cli, err := b.client()
	if err != nil {
		return nil, err
	}
	req := chatRequest(numbers)
	ctx, cancel := context.WithTimeout(context.Background(), 70*time.Second)
	defer cancel()
	resp, err := cli.GetOrCreateConversation(ctx, req)
	if err == nil && resp.GetStatus() == gmproto.GetOrCreateConversationResponse_CREATE_RCS {
		// Everyone has RCS, so Google Messages wants to be told to make it an RCS group.
		name, create := "", true
		req.RCSGroupName, req.CreateRCSGroup = &name, &create
		resp, err = cli.GetOrCreateConversation(ctx, req)
	}
	if err != nil {
		return nil, err
	}
	if resp.GetConversation().GetConversationID() == "" {
		return nil, fmt.Errorf("Google Messages didn't start the chat: %s", resp.GetStatus())
	}
	b.remember(resp.GetConversation())
	return resp.GetConversation(), nil
}

func chatRequest(numbers []string) *gmproto.GetOrCreateConversationRequest {
	req := &gmproto.GetOrCreateConversationRequest{}
	for _, number := range numbers {
		req.Numbers = append(req.Numbers, &gmproto.ContactNumber{MysteriousInt: 2, Number: number, Number2: number})
	}
	return req
}

// send sends text, a file, or a file with a caption.
func (b *bridge) send(cmd command) error {
	id, conv, text := cmd.ID, cmd.Conv, cmd.Text
	cli, err := b.client()
	if err != nil {
		return err
	}
	b.dataLock.Lock()
	c := b.convs[conv]
	sims := b.sims
	b.dataLock.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 70*time.Second)
	defer cancel()
	if c == nil { // an older chat that isn't in the first page of the chat list
		if c, err = cli.GetConversation(ctx, conv); err != nil {
			return err
		}
		if c == nil {
			return errors.New("Google Messages doesn't know this chat")
		}
		b.remember(c)
	}
	var chosen *gmproto.SIMCard
	if cmd.Sim != "" {
		if chosen, err = b.waitForSIM(cmd.Sim); err != nil {
			return err
		}
	}
	var file *gmproto.MediaContent
	if cmd.Path != "" {
		data, readErr := os.ReadFile(cmd.Path)
		if readErr != nil {
			return errors.New("the attached file can't be read")
		}
		uploadCtx, cancelUpload := context.WithTimeout(context.Background(), 10*time.Minute)
		defer cancelUpload()
		if file, err = cli.UploadMedia(uploadCtx, data, cmd.Name, cmd.Mime); err != nil {
			return errors.New("the attached file could not be uploaded")
		}
	}
	sendCtx, cancelSend := context.WithTimeout(context.Background(), 70*time.Second)
	defer cancelSend()
	request := buildSend(id, c, sims, chosen, text, file)
	// Without this, Google Messages may send it as SMS when RCS can't reach someone.
	request.ForceRCS = cmd.ForceRCS && c.GetType() == gmproto.ConversationType_RCS
	if cmd.ReplyTo != "" && c.GetType() == gmproto.ConversationType_RCS { // SMS has no such thing
		request.Reply = &gmproto.ReplyPayload{MessageID: cmd.ReplyTo}
	}
	resp, err := cli.SendMessage(sendCtx, request)
	if err != nil {
		return err
	}
	if resp.GetStatus() != gmproto.SendMessageResponse_SUCCESS {
		return fmt.Errorf("Google Messages refused it: %s", resp.GetStatus())
	}
	return nil
}

// buildSend uses the chosen SIM, or without one the chat's own.
func buildSend(id string, c *gmproto.Conversation, sims []*gmproto.SIMCard, chosen *gmproto.SIMCard, text string, file *gmproto.MediaContent) *gmproto.SendMessageRequest {
	var parts []*gmproto.MessageInfo
	if file != nil {
		parts = append(parts, &gmproto.MessageInfo{Data: &gmproto.MessageInfo_MediaContent{MediaContent: file}})
	}
	if text != "" || file == nil {
		parts = append(parts, &gmproto.MessageInfo{
			Data: &gmproto.MessageInfo_MessageContent{MessageContent: &gmproto.MessageContent{Content: text}},
		})
	}
	sim, from := simFor(c, sims), c.GetDefaultOutgoingID()
	if chosen != nil {
		sim, from = chosen.GetSIMData().GetSIMPayload(), chosen.GetSIMParticipant().GetID()
	}
	return &gmproto.SendMessageRequest{
		ConversationID: c.GetConversationID(),
		MessagePayload: &gmproto.MessagePayload{
			TmpID:          id,
			TmpID2:         id,
			ConversationID: c.GetConversationID(),
			ParticipantID:  from,
			MessageInfo:    parts,
		},
		SIMPayload: sim,
		TmpID:      id,
	}
}

func (b *bridge) unpair() {
	b.pairNo.Add(1)
	b.qr.stop()
	b.lock.Lock()
	defer b.lock.Unlock()
	if b.cli != nil && b.cli.IsLoggedIn() {
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		if err := b.cli.Unpair(ctx); err != nil {
			b.log("unpair request failed: %v (remove it in Google Messages > Device pairing)", err)
		}
		cancel()
	}
	b.dropClient()
	b.auth = nil
	_ = os.Remove(b.path)
	b.state("unpaired", nil)
}

func (b *bridge) handle(c command) {
	var err error
	switch c.Op {
	case "dns":
		b.dnsLock.Lock()
		if ch := b.dnsWait[c.ID]; ch != nil {
			delete(b.dnsWait, c.ID)
			ch <- c.IPs
		}
		b.dnsLock.Unlock()
		return
	case "pair":
		err = b.pair(c.LanIP)
	case "pair_google":
		err = b.pairGoogle(c.Cookies, c.Token)
	case "connect":
		err = b.connect(c.Sync)
	case "disconnect":
		b.pairNo.Add(1)
		b.qr.stop()
		b.lock.Lock()
		b.dropClient()
		b.lock.Unlock()
		b.state("idle", nil)
	case "convs":
		var cli *libgm.Client
		if cli, err = b.client(); err == nil {
			err = b.listConvs(cli, 50)
		}
	case "msgs":
		if err = b.messages(c); err != nil {
			b.emit(obj{"ev": "msgs_failed", "conv": c.Conv, "tag": c.Tag})
		}
	case "allconvs":
		err = b.listAllConvs()
		b.emit(obj{"ev": "convs_done", "ok": err == nil})
	case "media":
		size, mime, mediaErr := b.saveMedia(c.MediaID, c.Key, c.Path)
		b.emit(obj{"ev": "media", "id": c.ID, "ok": mediaErr == nil, "size": size, "mime": mime})
		err = mediaErr
	case "read":
		err = b.markRead(c.Conv, c.ID)
	case "send":
		err = b.send(c)
		res := obj{"ev": "sent", "id": c.ID, "ok": err == nil}
		if err != nil {
			res["error"] = err.Error()
			res["no_sim"] = errors.Is(err, errNoSIM)
		}
		b.emit(res)
		return
	case "typing":
		err = b.setTyping(c)
	case "react":
		err = b.react(c)
		b.emit(obj{"ev": "reacted", "ok": err == nil})
	case "newconv":
		conv, chatErr := b.startChat(c.Numbers)
		res := obj{"ev": "newconv", "id": c.ID, "ok": chatErr == nil}
		if chatErr == nil {
			res["conv"] = convJSON(conv)
		}
		b.emit(res)
		err = chatErr
	case "unpair":
		b.unpair()
	default:
		err = errors.New("unknown command")
	}
	if err != nil {
		if c.Op == "pair" || c.Op == "pair_google" || c.Op == "connect" {
			b.state("error", err)
		} else {
			b.log("%s failed: %v", c.Op, err)
		}
	}
}

// --- conversion

func convJSON(c *gmproto.Conversation) obj {
	numbers := []string{}
	for _, p := range c.GetParticipants() {
		if number := p.GetID().GetNumber(); !p.GetIsMe() && number != "" {
			numbers = append(numbers, number)
		}
	}
	return obj{
		"numbers": numbers,
		"id":      c.GetConversationID(), "name": c.GetName(), "group": c.GetIsGroupChat(),
		"rcs": c.GetType() == gmproto.ConversationType_RCS, "unread": c.GetUnread(),
		"ts": c.GetLastMessageTimestamp() / 1000, "preview": c.GetLatestMessage().GetDisplayContent(),
		"sim":      c.GetDefaultOutgoingID(),
		"readonly": c.GetReadOnly(), "status": c.GetStatus().String(),
	}
}

// fileJSON describes an attachment. Falls back to the small preview while the full file isn't available.
// The id is empty when Google Messages has neither.
func fileJSON(m *gmproto.MediaContent) obj {
	id, key, preview := m.GetMediaID(), m.GetDecryptionKey(), false
	if id == "" {
		id, key, preview = m.GetThumbnailMediaID(), m.GetThumbnailDecryptionKey(), true
	}
	return obj{
		"id": id, "key": key, "preview": preview,
		"name": m.GetMediaName(), "size": m.GetSize(), "mime": m.GetMimeType(),
	}
}

func msgJSON(m *gmproto.Message) obj {
	var text []string
	files := []obj{}
	for _, part := range m.GetMessageInfo() {
		switch d := part.GetData().(type) {
		case *gmproto.MessageInfo_MessageContent:
			text = append(text, d.MessageContent.GetContent())
		case *gmproto.MessageInfo_MediaContent:
			files = append(files, fileJSON(d.MediaContent))
		case *gmproto.MessageInfo_LocationContent:
			text = append(text, d.LocationContent.GetMessageContent().GetContent())
		}
	}
	status := m.GetMessageStatus().GetStatus()
	n := int32(status)
	kind := "sms"
	switch m.GetType() {
	case 2, 3:
		kind = "mms"
	case 4:
		kind = "rcs"
	}
	sender := m.GetSenderParticipant().GetFullName()
	if sender == "" {
		sender = m.GetSenderParticipant().GetFormattedNumber()
	}
	return obj{
		"id": m.GetMessageID(), "tmp": m.GetTmpID(), "conv": m.GetConversationID(),
		"ts": m.GetTimestamp() / 1000, "kind": kind, "files": files,
		"deleted": n == 23 || n == 117 || n == 300,
		"in":      n >= 100 && n < 200, "system": n >= 200, "status": status.String(),
		"sender": sender, "text": strings.TrimSpace(strings.Join(text, "\n")),
	}
}

func main() {
	if len(os.Args) != 2 {
		fmt.Fprintln(os.Stderr, "usage: bridge <data dir>")
		os.Exit(2)
	}
	b := &bridge{
		path:    filepath.Join(os.Args[1], "session.json"),
		convs:   map[string]*gmproto.Conversation{},
		dnsWait: map[string]chan []string{},
	}
	b.emit(obj{"ev": "ready", "paired": b.load() == nil && b.auth.Browser != nil})
	in := bufio.NewReader(os.Stdin)
	var inOrder chains
	for {
		line, err := in.ReadBytes('\n')
		if err != nil {
			return // the app went away
		}
		var c command
		if json.Unmarshal(line, &c) != nil {
			b.log("bad command")
			continue
		}
		if c.Op == "send" || c.Op == "typing" {
			inOrder.run(c.Op+c.Conv, func() { b.handle(c) })
		} else {
			go b.handle(c)
		}
	}
}

// chains runs jobs with the same key one after the other, in the order they were given. Only for one goroutine.
type chains map[string]chan struct{}

func (c *chains) run(key string, job func()) {
	if *c == nil {
		*c = chains{}
	}
	before, done := (*c)[key], make(chan struct{})
	(*c)[key] = done
	go func() {
		defer close(done)
		if before != nil {
			<-before
		}
		job()
	}()
}
