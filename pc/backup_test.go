package main

import (
	"archive/zip"
	"bytes"
	"crypto/tls"
	"database/sql"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
)

const schema = `
CREATE TABLE conversations(id TEXT PRIMARY KEY, name TEXT, is_group INTEGER, is_rcs INTEGER, is_unread INTEGER, is_read_only INTEGER, last_message_at INTEGER, preview TEXT, address_key TEXT);
CREATE TABLE messages(id TEXT PRIMARY KEY, conversation_id TEXT, sent_at INTEGER, text TEXT, sender_name TEXT, is_incoming INTEGER, is_system INTEGER, is_rcs INTEGER, status TEXT, reactions TEXT DEFAULT '', sim_id INTEGER DEFAULT 0);
CREATE TABLE chat_options(conversation_id TEXT PRIMARY KEY, is_pinned INTEGER DEFAULT 0, is_blocked INTEGER DEFAULT 0, is_muted INTEGER DEFAULT 0, custom_name TEXT DEFAULT '');
CREATE TABLE chat_extras(conversation_id TEXT PRIMARY KEY, is_private INTEGER DEFAULT 0);
CREATE TABLE attachments(message_id TEXT NOT NULL, position INTEGER NOT NULL, mime TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, source TEXT NOT NULL, media_key TEXT NOT NULL, path TEXT NOT NULL DEFAULT '', failures INTEGER NOT NULL DEFAULT 0, retry_at INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(message_id, position));
CREATE TABLE file_texts(message_id TEXT, position INTEGER, text TEXT);
CREATE TABLE replies(id TEXT PRIMARY KEY, reply_to TEXT);`

func messagesZip(t *testing.T, statements ...string) []byte {
	t.Helper()
	path := filepath.Join(t.TempDir(), "messages.db")
	db, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	for _, statement := range append([]string{schema}, statements...) {
		if _, err := db.Exec(statement); err != nil {
			t.Fatal(err)
		}
	}
	db.Close()
	content, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var packed bytes.Buffer
	archive := zip.NewWriter(&packed)
	entry, _ := archive.Create(databaseFile)
	entry.Write(content)
	archive.Close()
	return packed.Bytes()
}

func chat(id, name string) string {
	return fmt.Sprintf("INSERT INTO conversations VALUES('%s','%s',0,1,0,0,1700000000000,'','')", id, name)
}

func message(id, chatID, text string, sentAt int64) string {
	return fmt.Sprintf("INSERT INTO messages VALUES('%s','%s',%d,'%s','Ann',1,0,1,'RECEIVED','',0)", id, chatID, sentAt, text)
}

type phone struct {
	t      *testing.T
	client *http.Client
	base   string
	token  string
}

func (p phone) send(method, path string, body []byte) (int, string) {
	p.t.Helper()
	request, _ := http.NewRequest(method, p.base+path, bytes.NewReader(body))
	request.Header.Set("X-Token", p.token)
	response, err := p.client.Do(request)
	if err != nil {
		p.t.Fatal(err)
	}
	defer response.Body.Close()
	answer, _ := io.ReadAll(response.Body)
	return response.StatusCode, string(answer)
}

func startComputer(t *testing.T) (*Computer, phone) {
	t.Helper()
	dataDir := t.TempDir()
	config, err := loadConfig(dataDir)
	if err != nil {
		t.Fatal(err)
	}
	folder, err := makeFolder(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	config.change(func(s *settings) { s.Folder = folder.path })
	computer := newComputer(config, dataDir)
	server := httptest.NewUnstartedServer(computer.phoneRoutes())
	server.TLS, err = config.read().tlsConfig()
	if err != nil {
		t.Fatal(err)
	}
	server.StartTLS()
	t.Cleanup(func() {
		server.Close()
		computer.saving.Lock()
		computer.reading.Lock()
		if computer.archive != nil {
			computer.archive.close()
		}
	})
	client := &http.Client{Timeout: 20 * time.Second, Transport: &http.Transport{TLSClientConfig: &tls.Config{InsecureSkipVerify: true}}}
	return computer, phone{t: t, client: client, base: server.URL}
}

func (p *phone) pairWith(c *Computer) {
	p.t.Helper()
	code := c.pairing.start(time.Now())
	fingerprint := c.config.read().fingerprint()
	request, _ := json.Marshal(map[string]string{"proof": proofOf(code, "phone", fingerprint), "name": "Test phone"})
	status, answer := p.send("POST", "/pair", request)
	var paired struct{ Proof, Token string }
	json.Unmarshal([]byte(answer), &paired)
	if status != 200 || paired.Proof != proofOf(code, "computer", fingerprint) {
		p.t.Fatalf("pairing: %d", status)
	}
	p.token = paired.Token
}

func TestOnlyThePairedPhoneGetsIn(t *testing.T) {
	computer, phone := startComputer(t)
	if status, _ := phone.send("GET", "/files", nil); status != http.StatusUnauthorized {
		t.Fatalf("not paired, but got %d", status)
	}
	phone.pairWith(computer)
	if status, _ := phone.send("GET", "/files", nil); status != 200 {
		t.Fatalf("paired, but got %d", status)
	}
	first := phone
	phone.pairWith(computer)
	if status, _ := first.send("GET", "/files", nil); status != http.StatusUnauthorized {
		t.Fatalf("the phone before still gets in: %d", status)
	}
}

func TestCodes(t *testing.T) {
	now := time.Now()
	var pairing Pairing
	code := pairing.start(now)
	if _, isRight := pairing.accept(proofOf(code, "phone", "other certificate"), "ours", now); isRight {
		t.Error("someone in between was let in")
	}
	if _, isRight := pairing.accept(proofOf(code, "phone", "ours"), "ours", now); !isRight {
		t.Error("the right code was refused")
	}
	if _, isRight := pairing.accept(proofOf(code, "phone", "ours"), "ours", now); isRight {
		t.Error("a code worked twice")
	}
	code = pairing.start(now)
	for range codeTries {
		pairing.accept("wrong", "ours", now)
	}
	if _, isRight := pairing.accept(proofOf(code, "phone", "ours"), "ours", now); isRight {
		t.Error("the code outlived too many tries")
	}
	code = pairing.start(now)
	if _, isRight := pairing.accept(proofOf(code, "phone", "ours"), "ours", now.Add(codeLifetime+time.Second)); isRight {
		t.Error("the code never ran out")
	}
	if _, isRight := new(Pairing).accept(proofOf("", "phone", "ours"), "ours", now); isRight {
		t.Error("an empty code was let in")
	}
}

func TestBackupAndRestore(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	full := messagesZip(t, chat("1", "Ann / Bo?"), message("a", "1", "<b>hi</b>", 1700000000000), message("b", "1", "later", 1700000001000),
		message("c", "1", "a year on", 1732000000000), "INSERT INTO attachments(message_id, position, mime, name, size, source, media_key, path) VALUES('b',0,'image/jpeg','',5,'gm:b','','b_0.jpg')", "INSERT INTO replies VALUES('b','a')",
		chat("2", "Secret"), message("s", "2", "locked away", 1700000000000), "INSERT INTO chat_extras VALUES('2',1)")
	if status, answer := phone.send("PUT", "/messages?date=2026-12-25", full); status != 200 {
		t.Fatalf("messages: %d %s", status, answer)
	}
	if status, _ := phone.send("PUT", "/media?name=b_0.jpg&done=1&total=1", []byte("photo")); status != 200 {
		t.Fatalf("media: %d", status)
	}
	if _, sizes := phone.send("GET", "/files", nil); strings.TrimSpace(sizes) != `{"b_0.jpg":5}` {
		t.Fatalf("files: %s", sizes)
	}
	if _, content := phone.send("GET", "/media?name=b_0.jpg", nil); content != "photo" {
		t.Fatal("the file came back different")
	}
	if _, content := phone.send("GET", "/messages", nil); content != string(full) {
		t.Fatal("the messages came back different")
	}
	computer.config.change(func(s *settings) {})
	computer.writePages()
	root := filepath.Join(computer.folder().path, pagesFolder)
	page, err := os.ReadFile(filepath.Join(root, "Ann Bo", "2023.html"))
	if err != nil {
		t.Fatal(err)
	}
	for _, wanted := range []string{"&lt;b&gt;hi&lt;/b&gt;", "../../media/b_0.jpg", "<blockquote>", `href="2024.html"`} {
		if !strings.Contains(string(page), wanted) {
			t.Errorf("not on the page: %s", wanted)
		}
	}
	if entries, _ := os.ReadDir(root); len(entries) != 2 {
		t.Errorf("the locked chat has a page: %v", entries)
	}
	computer.withArchive(func(archive *Archive) error {
		if found, err := archive.search("locked", 10); err != nil || len(found) != 0 {
			t.Errorf("the search shows a locked chat: %v %v", len(found), err)
		}
		if found, err := archive.search("LATER", 10); err != nil || len(found) != 1 || found[0].Quote == nil {
			t.Errorf("the search missed a message: %v %v", len(found), err)
		}
		if older, err := archive.messages("1", 1700000001000, "b", 10); err != nil || len(older) != 1 || older[0].ID != "a" {
			t.Errorf("older messages: %v %v", older, err)
		}
		if hidden, _ := archive.messages("2", 1<<62, "", 10); len(hidden) != 0 {
			t.Error("a locked chat can be opened")
		}
		return nil
	})
}

func TestLockingAChatRemovesItsPages(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	open := []string{chat("1", "Ann"), message("a", "1", "hi", 1700000000000)}
	phone.send("PUT", "/messages?date=2026-12-24", messagesZip(t, open...))
	computer.writePages()
	folder := filepath.Join(computer.folder().path, pagesFolder, "Ann")
	if _, err := os.Stat(folder); err != nil {
		t.Fatal(err)
	}
	phone.send("PUT", "/messages?date=2026-12-25", messagesZip(t, append(open, "INSERT INTO chat_extras VALUES('1',1)")...))
	computer.writePages()
	if _, err := os.Stat(folder); err == nil {
		t.Fatal("the pages of a locked chat are still there")
	}
}

func TestAnEmptyPhoneNeverReplacesAFullBackup(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	many := []string{chat("1", "Ann")}
	for index := range 10 {
		many = append(many, message(fmt.Sprint("m", index), "1", "hi", int64(1700000000000+index)))
	}
	full := messagesZip(t, many...)
	phone.send("PUT", "/messages?date=2026-12-25", full)
	phone.send("PUT", "/messages?date=2026-12-25", messagesZip(t, chat("1", "Ann"), message("n", "1", "new phone", 1700000000000)))
	if len(computer.folder().names(keptName)) != 1 {
		t.Fatal("the full copy wasn't put aside")
	}
	if _, content := phone.send("GET", "/messages", nil); content != string(full) {
		t.Fatal("a restore would give the nearly empty copy")
	}
}

func TestDamagedThingsAreRefused(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	good := messagesZip(t, chat("1", "Ann"), message("a", "1", "hi", 1700000000000))
	phone.send("PUT", "/messages?date=2026-12-25", good)
	if status, _ := phone.send("PUT", "/messages?date=2026-12-25", good[:len(good)/2]); status == 200 {
		t.Error("half a copy was taken")
	}
	if _, content := phone.send("GET", "/messages", nil); content != string(good) {
		t.Error("the good copy is gone")
	}
	for _, name := range []string{"..%2Fconfig.json", "a%2Fb.jpg", "C:x.jpg", ".hidden", "x.part", "", "a.jpg:stream"} {
		if status, _ := phone.send("PUT", "/media?name="+name, []byte("x")); status == 200 {
			t.Errorf("taken: %s", name)
		}
	}
	os.Remove(filepath.Join(computer.folder().path, markerFile))
	if status, _ := phone.send("PUT", "/media?name=a.jpg", []byte("x")); status != http.StatusServiceUnavailable {
		t.Errorf("written while the drive is away: %d", status)
	}
}

func TestAFileThatChangedIsKeptTwice(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	phone.send("PUT", "/media?name=a.jpg", []byte("first"))
	phone.send("PUT", "/media?name=a.jpg", []byte("second"))
	aside, _ := os.ReadDir(filepath.Join(computer.folder().path, replacedFolder))
	if _, content := phone.send("GET", "/media?name=a.jpg", nil); content != "second" || len(aside) != 1 {
		t.Fatalf("got %q, %d put aside", content, len(aside))
	}
}

func TestOutdatedCopies(t *testing.T) {
	var names []string
	for day := range 70 {
		names = append(names, "messages-"+time.Date(2026, 10, 1+day, 0, 0, 0, 0, time.UTC).Format("2006-01-02")+".zip")
	}
	outdated := outdatedCopies(names)
	kept := slices.DeleteFunc(slices.Clone(names), func(name string) bool { return slices.Contains(outdated, name) })
	if len(kept) != 9 || kept[0] != "messages-2026-10-31.zip" || kept[1] != "messages-2026-11-30.zip" {
		t.Fatalf("kept %v", kept)
	}
}

func TestFolderNames(t *testing.T) {
	for given, wanted := range map[string]string{"Ann: Bo/Cy": "Ann Bo Cy", "...": "Chat", "CON": "Chat CON", "Dad ": "Dad", `..\..\x`: "x"} {
		if got := folderName(given); got != wanted {
			t.Errorf("%q became %q", given, got)
		}
	}
	chats := []Chat{{ID: "1", Name: "Ann"}, {ID: "2", Name: "ann"}}
	first := chooseFolderNames(chats, nil)
	if first["1"] != "Ann" || first["2"] != "ann (2)" {
		t.Fatalf("%v", first)
	}
	again := chooseFolderNames([]Chat{chats[1], chats[0]}, first)
	if again["1"] != first["1"] || again["2"] != first["2"] {
		t.Fatalf("the names moved: %v", again)
	}
}

func TestFinding(t *testing.T) {
	finder, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer finder.Close()
	go answerFinders(finder, 1234)
	asker, _ := net.Dial("udp4", finder.LocalAddr().String())
	defer asker.Close()
	asker.Write([]byte(findQuestion))
	asker.SetReadDeadline(time.Now().Add(2 * time.Second))
	answer := make([]byte, 200)
	length, err := asker.Read(answer)
	if err != nil || !strings.HasPrefix(string(answer[:length]), findAnswer+"\n1234\n") {
		t.Fatalf("%q %v", answer[:length], err)
	}
}

func TestTheWindowIsClosedToWebsites(t *testing.T) {
	computer, _ := startComputer(t)
	listener, _ := net.Listen("tcp", "127.0.0.1:0")
	address, err := announceWindow(t.TempDir(), listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	go serveWindow(computer, listener, address)
	try := func(method, path, host string, isWindow bool) int {
		request, _ := http.NewRequest(method, path, nil)
		if host != "" {
			request.Host = host
		}
		if isWindow {
			request.Header.Set("X-Window", "1")
		}
		response, err := http.DefaultClient.Do(request)
		if err != nil {
			t.Fatal(err)
		}
		response.Body.Close()
		return response.StatusCode
	}
	for name, status := range map[string]int{
		"without the secret": try("GET", "http://"+listener.Addr().String()+"/api/chats", "", true),
		"another name":       try("GET", address+"api/chats", "evil.example", true),
		"a form on a site":   try("POST", address+"api/unpair", "", false),
	} {
		if status != http.StatusNotFound {
			t.Errorf("%s: %d", name, status)
		}
	}
	for _, path := range []string{"", "app.js", "api/state", "api/chats"} {
		if status := try("GET", address+path, "", false); status != 200 {
			t.Errorf("%q: %d", path, status)
		}
	}
}

// The same example is in the phone's HomeComputerTest.
func TestTheProofMatchesThePhones(t *testing.T) {
	if got := proofOf("K7QM2XPD9FTA", "phone", "abc"); got != "f4aedcd3fd1a28cb4e39432fad6679a08b8354eef74d752cf729352f9123d6de" {
		t.Fatal(got)
	}
}

// A connection that hangs must not keep the next try waiting.
func TestABrokenConnectionDoesNotBlockTheNext(t *testing.T) {
	computer, phone := startComputer(t)
	phone.pairWith(computer)
	hanging, feed := io.Pipe()
	defer feed.Close()
	request, _ := http.NewRequest("PUT", phone.base+"/media?name=a.jpg", hanging)
	request.ContentLength = 5
	request.Header.Set("X-Token", phone.token)
	go phone.client.Do(request)
	feed.Write([]byte("ph"))
	done := make(chan int, 1)
	go func() {
		status, _ := phone.send("PUT", "/media?name=a.jpg", []byte("photo"))
		done <- status
	}()
	select {
	case status := <-done:
		if status != 200 {
			t.Fatal(status)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("the second try is stuck behind the first")
	}
	if _, sizes := phone.send("GET", "/files", nil); strings.TrimSpace(sizes) != `{"a.jpg":5}` {
		t.Fatal(sizes)
	}
}
