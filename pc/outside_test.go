package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

const doorKeyExample = "00e3cde3fc35c57b79d688bef0651fbdb58a7e9c542b8daf6ef6373173d86819"

// throughTunnel does what the phone does away from home.
func throughTunnel(t *testing.T, computer *Computer, inside phone) (phone, string) {
	t.Helper()
	security, err := computer.config.read().tlsConfig()
	if err != nil {
		t.Fatal(err)
	}
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { listener.Close() })
	go computer.serveOutside(listener, security)
	address := "http://" + listener.Addr().String()
	header := http.Header{doorHeader: {doorKey(hashOf([]byte(inside.token)))}}
	inside.client = &http.Client{Transport: &http.Transport{TLSClientConfig: &tls.Config{InsecureSkipVerify: true}, DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		socket, _, err := websocket.Dial(ctx, address+"/door", &websocket.DialOptions{HTTPHeader: header})
		if err != nil {
			return nil, err
		}
		socket.SetReadLimit(-1)
		return websocket.NetConn(context.Background(), socket, websocket.MessageBinary), nil
	}}}
	return inside, address
}

// The same example is in HomeComputerTest.kt.
func TestDoorKeyMatchesThePhones(t *testing.T) {
	if key := doorKey(hashOf([]byte("cd"))); key != doorKeyExample {
		t.Fatal(key)
	}
}

func TestOutsideOnlyThePairedPhoneFindsADoor(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	away, address := throughTunnel(t, computer, phone)
	for _, path := range []string{"/", "/door", "/files", "/hello", "/pair"} {
		response, err := http.Get(address + path)
		if err != nil {
			t.Fatal(err)
		}
		response.Body.Close()
		if response.StatusCode != http.StatusNotFound {
			t.Errorf("%s answered %d to a stranger", path, response.StatusCode)
		}
	}
	if status, _ := away.send("GET", "/hello", nil); status != 200 {
		t.Fatalf("the phone gets %d", status)
	}
	if status, _ := away.send("POST", "/pair", nil); status != http.StatusNotFound {
		t.Errorf("pairing from outside gives %d", status)
	}
	photo := []byte(strings.Repeat("photo", 200_000))
	if status, answer := away.send("PUT", "/media?name=big.jpg&done=1&total=1", photo); status != 200 {
		t.Fatalf("a file through the tunnel: %d %s", status, answer)
	}
	if _, answer := away.send("GET", "/media?name=big.jpg", nil); answer != string(photo) {
		t.Error("the file isn't the same")
	}
	away.token = "wrong"
	if status, _ := away.send("GET", "/hello", nil); status != http.StatusUnauthorized {
		t.Errorf("a wrong token gives %d", status)
	}
	computer.config.change(func(s *settings) { s.Phone = nil })
	if _, _, err := websocket.Dial(context.Background(), address+"/door", &websocket.DialOptions{HTTPHeader: http.Header{doorHeader: {doorKey(hashOf([]byte(phone.token)))}}}); err == nil {
		t.Error("a phone that was disconnected still finds the door")
	}
}

func TestOneConnectionFromOutsideLasts(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	away, _ := throughTunnel(t, computer, phone)
	dialed := 0
	transport := away.client.Transport.(*http.Transport)
	dial := transport.DialContext
	transport.DialContext = func(ctx context.Context, network, address string) (net.Conn, error) {
		dialed++
		return dial(ctx, network, address)
	}
	for range 300 {
		if status, _ := away.send("GET", "/hello", nil); status != 200 {
			t.Fatal(status)
		}
		if status, _ := away.send("POST", "/news", []byte("{}")); status != 200 {
			t.Fatal(status)
		}
	}
	if dialed != 1 {
		t.Errorf("%d connections for 600 requests", dialed)
	}
}

type lineAnswer struct {
	Copy    int64
	Replies []offeredReply
}

func (p phone) line(query string) lineAnswer {
	p.t.Helper()
	status, content := p.send("GET", "/line?"+query, nil)
	var answer lineAnswer
	if err := json.Unmarshal([]byte(content), &answer); status != 200 || err != nil {
		p.t.Fatalf("line: %d %v", status, err)
	}
	return answer
}

func TestRepliesReachThePhoneOnce(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	copied := phone.line("").Copy
	waited := make(chan lineAnswer)
	go func() { waited <- phone.line(fmt.Sprintf("copy=%d", copied)) }()
	time.Sleep(50 * time.Millisecond)
	if !computer.state().IsPhoneHere {
		t.Error("the open line isn't noticed")
	}
	computer.replies.add(Reply{Kind: kindText, ChatID: "c1", Text: "hello"}, time.Now())
	answer := <-waited
	if len(answer.Replies) != 1 || answer.Replies[0].Text != "hello" || answer.Replies[0].ChatID != "c1" {
		t.Fatalf("got %+v", answer)
	}
	if again := phone.line(fmt.Sprintf("copy=%d", copied)); len(again.Replies) != 1 || again.Replies[0].ID != answer.Replies[0].ID {
		t.Fatal("an unconfirmed reply has to come again, as the same one")
	}
	computer.replies.settle([]string{answer.Replies[0].ID}, nil)
	if left := computer.replies.all(time.Now()); len(left) != 0 {
		t.Errorf("still waiting: %+v", left)
	}
}

func TestOldRepliesDontGoOut(t *testing.T) {
	replies := newReplies()
	now := time.Now()
	replies.add(Reply{Kind: kindText, ChatID: "c1", Text: "late"}, now)
	if offered, _ := replies.offer(now.Add(replyLimit+time.Second), true, nil); len(offered) != 0 {
		t.Fatal("offered after the limit")
	}
	failed := replies.all(now)[0]
	if !failed.IsFailed || replies.remove(failed.ID) == nil {
		t.Error("it should say so, and be removable")
	}
	replies.add(Reply{Kind: kindText, ChatID: "c1", Text: "maybe there"}, now)
	offered, _ := replies.offer(now, true, nil)
	if replies.remove(offered[0].ID) != nil || replies.all(now.Add(time.Hour))[0].IsFailed {
		t.Error("the phone may have it, so only the phone can say")
	}
	replies.settle(nil, []string{offered[0].ID})
	if !replies.all(now)[0].IsFailed {
		t.Error("refused by the phone")
	}
}

func TestNewsChangesWhatIsShown(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	backup := messagesZip(t, chat("c1", "Ann"), chat("c2", "Bob"), message("old", "c1", "before", 1000), message("m1", "c1", "deleted later", 5000), message("tmp_1", "c1", "sending", 6000))
	if status, _ := phone.send("PUT", "/messages?date=2026-12-29", backup); status != 200 {
		t.Fatal(status)
	}
	tell := func(format string, values ...any) (int, string) {
		return phone.send("POST", "/news", fmt.Appendf(nil, format, values...))
	}
	if status, _ := tell(`{"copy":1}`); status != http.StatusConflict {
		t.Fatalf("news for another copy: %d", status)
	}
	const newMessage = `{"message":{"id":"m2","conversation_id":"c1","sent_at":1798491413123,"text":"it's new","sender_name":"Ann","is_incoming":1,"is_system":0,"is_rcs":1,"status":"RECEIVED","reactions":"","unknown);--":1},"files":[{"message_id":"m2","position":0,"mime":"image/jpeg","name":"a","size":5,"source":"gm:1","media_key":"","path":"new.jpg"}],"replyTo":"old"}`
	const chats = `"chats":[{"chat":{"id":"c1","name":"Ann","is_group":0,"is_rcs":1,"last_message_at":1798491413123,"preview":"it's new"},"options":{"conversation_id":"c1","custom_name":"Annie"}}]`
	copied := computer.shownCopy()
	status, answer := tell(`{"copy":%d,"isFull":true,"since":2000,%s,"messages":[%s]}`, copied, chats, newMessage)
	if status != 200 || !strings.Contains(answer, "new.jpg") {
		t.Fatalf("%d %s", status, answer)
	}
	read := func() string {
		var described []string
		computer.withArchive(func(archive *Archive) error {
			found, err := archive.messages("c1", 1<<62, "", 10)
			if err != nil {
				t.Fatal(err)
			}
			for _, one := range found {
				described = append(described, fmt.Sprintf("%s:%s:%d:%d:%v", one.ID, one.Text, one.SentAt, len(one.Files), one.Quote != nil))
			}
			all, err := archive.chats()
			if err != nil {
				t.Fatal(err)
			}
			for _, one := range all {
				described = append(described, one.Name)
			}
			return nil
		})
		return strings.Join(described, " | ")
	}
	if now := read(); now != "old:before:1000:0:false | m2:it's new:1798491413123:1:true | Annie" {
		t.Errorf("after full news: %s", now)
	}
	if status, _ := tell(`{"copy":%d,"gone":["m2"],"chats":[{"chat":{"id":"c1","name":"Ann","is_group":0,"is_rcs":1,"last_message_at":1,"preview":""},"extras":{"conversation_id":"c1","is_private":1}}]}`, copied); status != 200 {
		t.Fatal(status)
	}
	if now := read(); now != "" {
		t.Errorf("a chat locked on the phone still shows: %s", now)
	}
}

// recorder stands in for Windows.
type recorder struct {
	alerts []string
	unread int
}

func (r *recorder) alert(title, text, chatID string) {
	r.alerts = append(r.alerts, title+"/"+text+"/"+chatID)
}
func (r *recorder) setUnread(count int) { r.unread = count }

func TestAlertsAndUnread(t *testing.T) {
	computer, phone := startComputer(t)
	screen := &recorder{}
	computer.desktop = screen
	phone.pairWith(computer)
	phone.send("PUT", "/messages?date=2026-12-29", messagesZip(t, chat("c1", "Ann"), chat("c2", "Bob"), message("old", "c1", "before", 1000)))
	tell := func(id, chatID, text string, extras string) {
		t.Helper()
		var packed bytes.Buffer
		writer := gzip.NewWriter(&packed)
		fmt.Fprintf(writer, `{"copy":%d,"alerts":[%q],"chats":[{"chat":{"id":%q,"name":%q,"is_group":0,"is_rcs":1,"preview":"","is_unread":1,"last_message_at":2000}%s,"look":{"colors":{"in":"#123456"},"photo":"cGhvdG8="}}],"messages":[{"message":{"id":%q,"conversation_id":%q,"sent_at":2000,"text":%q,"sender_name":"","is_incoming":1,"is_system":0,"is_rcs":1,"status":"RECEIVED","reactions":"","sim_id":0}}]}`,
			computer.shownCopy(), id, chatID, chatID, extras, id, chatID, text)
		writer.Close()
		request, _ := http.NewRequest("POST", phone.base+"/news", &packed)
		request.Header.Set("X-Token", phone.token)
		request.Header.Set("Content-Encoding", "gzip")
		if response, err := phone.client.Do(request); err != nil || response.StatusCode != 200 {
			t.Fatal(response, err)
		}
	}
	tell("m1", "c1", "hello", "")
	tell("m1", "c1", "hello", "") // the answer got lost, so the phone says it again
	tell("m2", "c2", "secret", `,"extras":{"conversation_id":"c2","is_private":1}`)
	if fmt.Sprint(screen.alerts) != "[c1/hello/c1]" || screen.unread != 1 {
		t.Fatalf("alerts %v, unread %d", screen.alerts, screen.unread)
	}
	computer.withArchive(func(archive *Archive) error {
		chats, _ := archive.chats()
		computer.looks.dress(chats)
		if len(chats) != 1 || !chats[0].IsUnread || string(chats[0].Look) != `{"in":"#123456"}` || chats[0].Photo == "" {
			t.Errorf("the chat looks wrong: %+v", chats)
		}
		return nil
	})
	computer.noteLooking("c1")
	tell("m3", "c1", "while looking", "")
	computer.noteLooking("")
	computer.config.change(func(s *settings) { s.Alerts = alertsWithName })
	tell("m4", "c1", "not for others", "")
	if len(screen.alerts) != 2 || screen.alerts[1] != "c1/New message/c1" {
		t.Errorf("alerts %v", screen.alerts)
	}
	if err := computer.readChat("c1"); err != nil || screen.unread != 0 {
		t.Fatal(err, screen.unread)
	}
	if answer := phone.line("can=2"); len(answer.Replies) != 1 || answer.Replies[0].Kind != kindRead || answer.Replies[0].UpTo != 2000 {
		t.Errorf("the phone isn't told it was read: %+v", answer.Replies)
	}
	if len(computer.state().Replies) != 0 {
		t.Error("reading shows as a message that waits")
	}
}

// 0.41 would send anything but a plain text as an empty message.
func TestAnOldPhoneOnlyGetsPlainTexts(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	now := time.Now()
	for _, reply := range []Reply{
		{Kind: kindReact, ChatID: "c1", Message: "m", Emoji: "x"}, {Kind: kindRead, ChatID: "c1", UpTo: 1}, {Kind: kindText, People: []string{"555"}, Text: "new"},
		{Kind: kindText, ChatID: "c1", Text: "answer", ReplyTo: "m"}, {Kind: kindText, ChatID: "c1", Files: []OutgoingFile{{ID: "a"}}}, {Kind: kindText, ChatID: "c1", Text: "plain"},
	} {
		computer.replies.add(reply, now)
	}
	if old := phone.line("copy=0").Replies; len(old) != 1 || old[0].Text != "plain" {
		t.Errorf("an old phone gets %+v", old)
	}
	if all := phone.line("copy=0&can=2").Replies; len(all) != 6 {
		t.Errorf("a new phone gets %d of 6", len(all))
	}
}

func TestAFileFromTheWindowReachesPhoneAndBackup(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	attach := httptest.NewRecorder()
	computer.attach(attach, httptest.NewRequest("POST", "/api/attach?name=..%5Cmy+photo.JPG&mime=image/jpeg", strings.NewReader("photo")))
	var file OutgoingFile
	json.Unmarshal(attach.Body.Bytes(), &file)
	computer.replies.add(Reply{Kind: kindText, ChatID: "c1", Files: []OutgoingFile{file}}, time.Now())
	offered := phone.line("can=2").Replies[0]
	path := offered.Files[0].Path
	if path != "sent-"+offered.ID+"-0.jpg" {
		t.Fatalf("named %s", path)
	}
	if _, content := phone.send("GET", "/outgoing?file="+path, nil); content != "photo" {
		t.Fatalf("the phone gets %q", content)
	}
	if status, _ := phone.send("GET", "/outgoing?file=..%2Fconfig.json", nil); status != http.StatusNotFound {
		t.Error("the phone can read other files")
	}
	if missing := computer.missingFiles([]messageNews{{Files: []row{{"path": path}}}}); len(missing) != 0 {
		t.Error("the phone is asked for a file that came from here")
	}
	computer.replies.add(Reply{Kind: kindText, ChatID: "c1", Text: "meanwhile"}, time.Now())
	if others := phone.line("can=2&copy=1&busy=" + offered.ID).Replies; len(others) != 1 || others[0].Text != "meanwhile" {
		t.Errorf("while the phone is busy with one it gets %+v", others)
	}
	phone.send("POST", "/settled?taken="+offered.ID+"&placed="+url.QueryEscape(`{"`+offered.ID+`":"c9"}`), nil)
	if _, content := phone.send("GET", "/media?name="+path, nil); content != "photo" {
		t.Error("it isn't in the backup")
	}
	if left, _ := os.ReadDir(filepath.Join(computer.dataDir, outgoingFolder)); len(left) != 0 || computer.state().Placed[offered.ID] != "c9" {
		t.Error("it is still waiting")
	}
}

func TestTheCheckNoticesWhatIsGone(t *testing.T) {
	computer, phone := startComputer(t)
	screen := &recorder{}
	computer.desktop = screen
	phone.pairWith(computer)
	phone.send("PUT", "/messages?date=2026-12-29", messagesZip(t, chat("c1", "Ann"), message("m", "c1", "hi", 1000)))
	for _, name := range []string{"a.jpg", "b.jpg"} {
		phone.send("PUT", "/media?name="+name, []byte("photo"))
	}
	look := func() Check { computer.checkBackup(); return computer.config.read().Check }
	if check := look(); check.Problem != "" || check.Files != 2 || check.Messages != 1 {
		t.Fatalf("a good backup: %+v", check)
	}
	media := filepath.Join(computer.folder().path, mediaFolder)
	os.Remove(filepath.Join(media, "a.jpg"))
	os.WriteFile(filepath.Join(media, "b.jpg"), []byte("ph"), 0o600)
	computer.noteFiles() // a backup finishes meanwhile, which must not hide it
	if check := look(); !strings.HasPrefix(check.Problem, "2 photos") || len(screen.alerts) != 1 {
		t.Fatalf("a file gone and one cut short: %+v", check)
	}
	if computer.acceptLoss(); look().Problem != "" {
		t.Error("it goes on about what the user knows")
	}
	os.WriteFile(computer.folder().newestDaily(), []byte("not a zip"), 0o600)
	if check := look(); !strings.Contains(check.Problem, "damaged") {
		t.Errorf("a damaged copy: %+v", check)
	}
}
