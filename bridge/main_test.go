package main

import (
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"testing/iotest"

	"go.mau.fi/mautrix-gmessages/pkg/libgm"
	"go.mau.fi/mautrix-gmessages/pkg/libgm/gmproto"
)

func TestQRPage(t *testing.T) {
	var q qrPage
	url, err := q.start("127.0.0.1")
	if err != nil {
		t.Fatal(err)
	}
	png, _ := renderQR("https://example.com/x")
	q.set(png)
	r, err := http.Get(url + "/qr.png")
	if err != nil {
		t.Fatal(err)
	}
	got, _ := io.ReadAll(r.Body)
	if string(got) != string(png) {
		t.Fatal("wrong image")
	}
	if r, _ = http.Get("http://127.0.0.1:8765/"); r.StatusCode != 404 {
		t.Fatal("page reachable without code")
	}
	q.stop()
	if _, err = http.Get(url); err == nil {
		t.Fatal("still running")
	}
}

func TestMessages(t *testing.T) {
	m := &gmproto.Message{MessageID: "1", Type: 4, Timestamp: 5000000,
		MessageStatus: &gmproto.MessageStatus{Status: gmproto.MessageStatusType_INCOMING_COMPLETE},
		MessageInfo:   []*gmproto.MessageInfo{{Data: &gmproto.MessageInfo_MessageContent{MessageContent: &gmproto.MessageContent{Content: "hi"}}}}}
	o := msgJSON(m)
	if o["kind"] != "rcs" || o["in"] != true || o["text"] != "hi" || o["ts"] != int64(5000) {
		t.Fatal(o)
	}
	req := buildSend("t", &gmproto.Conversation{ConversationID: "c", DefaultOutgoingID: "me"}, nil, nil, "yo", nil)
	if req.MessagePayload.ParticipantID != "me" || req.ConversationID != "c" || msgText(req) != "yo" {
		t.Fatal(req)
	}
}

func TestSendsFilesWithOrWithoutCaption(t *testing.T) {
	c := &gmproto.Conversation{ConversationID: "c"}
	file := &gmproto.MediaContent{MediaID: "m"}
	parts := buildSend("t", c, nil, nil, "", file).MessagePayload.MessageInfo
	if len(parts) != 1 || parts[0].GetMediaContent().GetMediaID() != "m" {
		t.Fatal(parts)
	}
	parts = buildSend("t", c, nil, nil, "look", file).MessagePayload.MessageInfo
	if len(parts) != 2 || parts[1].GetMessageContent().GetContent() != "look" {
		t.Fatal(parts)
	}
}

func TestReactionsKnowWhichIsMine(t *testing.T) {
	m := &gmproto.Message{Reactions: []*gmproto.ReactionEntry{
		{Data: gmproto.MakeReactionData("\U0001F44D"), ParticipantIDs: []string{"me", "7"}},
		{Data: gmproto.MakeReactionData("\U0001F602"), ParticipantIDs: []string{"7"}},
		{Data: gmproto.MakeReactionData("\U0001F622")},
	}}
	list := reactionsJSON(m, "me")
	if len(list) != 2 || list[0]["mine"] != true || list[0]["count"] != 2 || list[1]["mine"] != false {
		t.Fatal(list)
	}
}

func TestNewChatAsksForEveryNumber(t *testing.T) {
	numbers := chatRequest([]string{"+15550100001", "+15550100002"}).Numbers
	if len(numbers) != 2 || numbers[1].Number != "+15550100002" || numbers[1].Number2 != "+15550100002" {
		t.Fatal(numbers)
	}
}

func TestConversationNumbersLeaveMeOut(t *testing.T) {
	c := &gmproto.Conversation{ConversationID: "c", Participants: []*gmproto.Participant{
		{IsMe: true, ID: &gmproto.SmallInfo{Number: "+15550100001"}},
		{ID: &gmproto.SmallInfo{Number: "+15550100002"}},
	}}
	numbers := convJSON(c)["numbers"].([]string)
	if len(numbers) != 1 || numbers[0] != "+15550100002" {
		t.Fatal(numbers)
	}
}

func TestGooglePairingIsNotSavedHalfway(t *testing.T) {
	b := &bridge{path: filepath.Join(t.TempDir(), "session.json")}
	ad := libgm.NewAuthData()
	b.unsaved.Store(ad)
	b.save(ad)
	if _, err := os.Stat(b.path); err == nil {
		t.Fatal("saved before pairing finished")
	}
	b.unsaved.CompareAndSwap(ad, nil)
	b.save(ad)
	if _, err := os.Stat(b.path); err != nil {
		t.Fatal(err)
	}
	if b.pairGoogle(map[string]string{"SID": "x"}, "") == nil {
		t.Fatal("accepted an incomplete sign-in")
	}
}

func TestGroupSenderComesFromTheChat(t *testing.T) {
	b := &bridge{convs: map[string]*gmproto.Conversation{"g": {ConversationID: "g", Participants: []*gmproto.Participant{
		{FullName: "Ann", ID: &gmproto.SmallInfo{ParticipantID: "7"}},
	}}}}
	if o := b.namedMsgJSON(&gmproto.Message{ConversationID: "g", ParticipantID: "7"}); o["sender"] != "Ann" {
		t.Fatal(o)
	}
	if o := b.namedMsgJSON(&gmproto.Message{ConversationID: "unknown", ParticipantID: "7"}); o["sender"] != "" {
		t.Fatal(o)
	}
}

func TestAttachmentsAreListedSeparately(t *testing.T) {
	o := msgJSON(&gmproto.Message{MessageID: "1", MessageInfo: []*gmproto.MessageInfo{
		{Data: &gmproto.MessageInfo_MessageContent{MessageContent: &gmproto.MessageContent{Content: "look"}}},
		{Data: &gmproto.MessageInfo_MediaContent{MediaContent: &gmproto.MediaContent{MediaID: "m", MimeType: "image/png", DecryptionKey: []byte{1}}}},
		{Data: &gmproto.MessageInfo_MediaContent{MediaContent: &gmproto.MediaContent{ThumbnailMediaID: "small"}}},
		{Data: &gmproto.MessageInfo_MediaContent{MediaContent: &gmproto.MediaContent{}}},
	}})
	files := o["files"].([]obj)
	if o["text"] != "look" || len(files) != 3 || files[0]["id"] != "m" || files[1]["id"] != "small" || files[1]["preview"] != true || files[2]["id"] != "" {
		t.Fatal(o)
	}
}

func TestFilesAppearOnlyWhenComplete(t *testing.T) {
	path := filepath.Join(t.TempDir(), "a")
	size, mime, err := writeWhole(strings.NewReader("\x89PNG\r\n\x1a\nrest"), path)
	if err != nil || size != 12 || mime != "image/png" {
		t.Fatal(size, mime, err)
	}
	broken := filepath.Join(t.TempDir(), "b")
	if _, _, err = writeWhole(iotest.ErrReader(io.ErrUnexpectedEOF), broken); err == nil {
		t.Fatal("no error")
	}
	if left, _ := os.ReadDir(filepath.Dir(broken)); len(left) != 0 {
		t.Fatal("left a partial file behind")
	}
}

func msgText(r *gmproto.SendMessageRequest) string {
	return r.MessagePayload.MessageInfo[0].GetMessageContent().GetContent()
}

func TestSendsFromTheChosenSIMOnly(t *testing.T) {
	card := func(id string, number int32) *gmproto.SIMCard {
		return &gmproto.SIMCard{SIMParticipant: &gmproto.SIMParticipant{ID: id},
			SIMData: &gmproto.SIMData{SIMPayload: &gmproto.SIMPayload{SIMNumber: number}, CarrierName: "n" + id, FormattedPhoneNumber: "555"}}
	}
	sims := []*gmproto.SIMCard{card("a", 1), card("b", 2)}
	c := &gmproto.Conversation{ConversationID: "c", DefaultOutgoingID: "a"}
	if req := buildSend("t", c, sims, nil, "x", nil); req.SIMPayload.SIMNumber != 1 || req.MessagePayload.ParticipantID != "a" {
		t.Fatal("without a choice the chat's own SIM is used", req)
	}
	if req := buildSend("t", c, sims, sims[1], "x", nil); req.SIMPayload.SIMNumber != 2 || req.MessagePayload.ParticipantID != "b" {
		t.Fatal("the chosen SIM must be used", req)
	}
	b := &bridge{sims: sims[:1]}
	if _, err := b.waitForSIM("b"); err != errNoSIM {
		t.Fatal("a missing SIM must stop the message, not swap it", err)
	}
	if list := simsJSON(sims); len(list) != 2 || list[1]["number"] != int32(2) || list[0]["phone"] != "555" || list[0]["rcs"] != false {
		t.Fatal(list)
	}
	b.sims = sims
	b.convs = map[string]*gmproto.Conversation{}
	if o := b.namedMsgJSON(&gmproto.Message{ParticipantID: "b"}); o["sim"] != "b" {
		t.Fatal(o)
	}
	if o := b.namedMsgJSON(&gmproto.Message{ParticipantID: "someone"}); o["sim"] != nil {
		t.Fatal(o)
	}
}

func TestMessagesOfOneChatKeepTheirOrder(t *testing.T) {
	var inOrder chains
	const count = 200
	got, other := make(chan int, count), make(chan struct{})
	hold := make(chan struct{})
	inOrder.run("a", func() { <-hold })
	for i := 0; i < count; i++ {
		inOrder.run("a", func() { got <- i })
	}
	inOrder.run("b", func() { close(other) })
	<-other // another chat doesn't wait
	if len(got) != 0 {
		t.Fatal("did not wait for the first one")
	}
	close(hold)
	for i := 0; i < count; i++ {
		if n := <-got; n != i {
			t.Fatalf("got %d instead of %d", n, i)
		}
	}
}
