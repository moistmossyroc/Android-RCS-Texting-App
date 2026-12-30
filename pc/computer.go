package main

import (
	"crypto/subtle"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"time"
)

// Computer ties together what the phone sends and what the window shows.
type Computer struct {
	config  *Config
	dataDir string
	pairing Pairing
	saving  sync.Mutex // one change to the folder at a time

	reading sync.RWMutex // held for as long as someone reads the copy
	archive *Archive

	mutex        sync.RWMutex
	messageCount int
	isShrunk     bool // the last copy had far fewer messages, so the readable pages were left alone
	progress     Progress
	problem      string
	copyID       int64 // another one each time another copy is shown
	changes      int   // grows with everything the window should show
	openLines    int
	lineSeenAt   time.Time

	phoneCan  int               // what the phone's version understands, see [canDoAll]
	placed    map[string]string // which chat a message to new people went into, by the id of the reply
	wanted    Wanted
	lookingAt string
	lookedAt  time.Time
	unread    int

	checking sync.Mutex
	replies  *Replies
	looks    *Looks
	known    *KnownFiles
	desktop  Desktop       // nil in tests
	window   *windowKeeper // nil in tests
}

// canDoAll is what a phone says that knows photos, new chats, reactions and reading. Before 0.42 it only knew plain texts.
const canDoAll = 2

// Progress is what the window shows while the phone sends.
type Progress struct {
	Done     int       `json:"done"`
	Total    int       `json:"total"`
	IsPaused bool      `json:"isPaused"`
	SeenAt   time.Time `json:"-"`
}

func newComputer(config *Config, dataDir string) *Computer {
	return &Computer{config: config, dataDir: dataDir, replies: newReplies(), placed: map[string]string{}, looks: loadLooks(dataDir), known: loadKnownFiles(dataDir)}
}

func (c *Computer) folder() Folder { return Folder{c.config.read().Folder} }

func (c *Computer) setProblem(problem string) {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	c.problem = problem
}

// showNewest opens the last copy in the folder. Quiet when there is none yet.
func (c *Computer) showNewest() {
	old, _ := filepath.Glob(filepath.Join(c.dataDir, "view-*.db*"))
	for _, path := range old {
		os.Remove(path)
	}
	newest := c.folder().newestDaily()
	if newest == "" {
		return
	}
	archive, count, err := c.unpack(newest)
	if err != nil {
		log.Printf("opening the last copy: %v", err)
		return
	}
	c.show(archive, count)
}

// unpack puts the messages on this computer's own drive: a database on a network drive is slow and can't be locked.
func (c *Computer) unpack(zipPath string) (*Archive, int, error) {
	target := filepath.Join(c.dataDir, fmt.Sprintf("view-%d.db", time.Now().UnixNano()))
	if err := unpackMessages(zipPath, target); err != nil {
		os.Remove(target)
		return nil, 0, err
	}
	archive, count, err := openArchive(target)
	if err != nil {
		os.Remove(target)
	}
	return archive, count, err
}

func (c *Computer) show(archive *Archive, count int) {
	c.reading.Lock()
	if c.archive != nil {
		c.archive.close()
	}
	c.archive = archive
	c.reading.Unlock()
	c.mutex.Lock()
	c.messageCount = count
	c.copyID = time.Now().UnixNano() / 1000 // as a number every JSON reader can hold
	c.changes++
	c.mutex.Unlock()
	c.refreshUnread()
	c.replies.wakeAll() // the phone adds what this copy doesn't have yet
}

// withArchive keeps the copy open while [use] reads it. Does nothing when there is none.
func (c *Computer) withArchive(use func(*Archive) error) error {
	c.reading.RLock()
	defer c.reading.RUnlock()
	if c.archive == nil {
		return nil
	}
	return use(c.archive)
}

// receive waits for the phone. It tries again when the address is taken or the network isn't up yet.
func (c *Computer) receive(address string) {
	for {
		err := c.listen(address)
		log.Printf("waiting for the phone: %v", err)
		c.setProblem("Another program uses the connection this one needs. Trying again.")
		time.Sleep(10 * time.Second)
	}
}

func (c *Computer) listen(address string) error {
	security, err := c.config.read().tlsConfig()
	if err != nil {
		return err
	}
	listener, err := net.Listen("tcp", address)
	if err != nil {
		return err
	}
	c.setProblem("")
	if finder, err := net.ListenPacket("udp4", address); err == nil {
		defer finder.Close()
		go answerFinders(finder, listener.Addr().(*net.TCPAddr).Port)
	} else {
		log.Printf("the phone can't find this computer by itself: %v", err)
	}
	server := newPhoneServer(c.phoneRoutes())
	server.TLSConfig = security
	return server.ServeTLS(listener, "", "")
}

func (c *Computer) phoneRoutes() http.Handler {
	routes := http.NewServeMux()
	routes.HandleFunc("POST /pair", c.pair)
	routes.Handle("/", c.pairedRoutes())
	return routes
}

// pairedRoutes is also what can be reached from outside. Pairing isn't part of it.
func (c *Computer) pairedRoutes() http.Handler {
	routes := http.NewServeMux()
	routes.HandleFunc("GET /hello", c.fromPairedPhone(c.sayHello))
	routes.HandleFunc("GET /outgoing", c.fromPairedPhone(c.giveOutgoing))
	routes.HandleFunc("GET /line", c.fromPairedPhone(c.waitForReplies))
	routes.HandleFunc("POST /settled", c.fromPairedPhone(c.noteSettled))
	routes.HandleFunc("POST /news", c.fromPairedPhone(c.takeNews))
	routes.HandleFunc("GET /files", c.fromPhone(c.sendSizes))
	routes.HandleFunc("PUT /media", c.fromPhone(c.takeMedia))
	routes.HandleFunc("GET /media", c.fromPhone(c.giveMedia))
	routes.HandleFunc("PUT /messages", c.fromPhone(c.takeMessages))
	routes.HandleFunc("GET /messages", c.fromPhone(c.giveMessages))
	routes.HandleFunc("POST /finish", c.fromPhone(c.finish))
	return routes
}

func (c *Computer) fromPairedPhone(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		phone := c.config.read().Phone
		given := hashOf([]byte(r.Header.Get("X-Token")))
		if phone == nil || subtle.ConstantTimeCompare([]byte(given), []byte(phone.TokenHash)) != 1 {
			http.Error(w, "not paired", http.StatusUnauthorized)
			return
		}
		next(w, r)
	}
}

// fromPhone is for everything that needs the backup folder.
func (c *Computer) fromPhone(next http.HandlerFunc) http.HandlerFunc {
	return c.fromPairedPhone(func(w http.ResponseWriter, r *http.Request) {
		if err := c.folder().check(); err != nil {
			c.setProblem("The backup folder can't be reached. Is the drive connected?")
			http.Error(w, err.Error(), http.StatusServiceUnavailable)
			return
		}
		next(w, r)
	})
}

func (c *Computer) pair(w http.ResponseWriter, r *http.Request) {
	var request struct{ Proof, Name string }
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&request) != nil {
		http.Error(w, "unreadable", http.StatusBadRequest)
		return
	}
	answer, isRight := c.pairing.accept(request.Proof, c.config.read().fingerprint(), time.Now())
	if !isRight {
		http.Error(w, "wrong code", http.StatusForbidden)
		return
	}
	token := newToken()
	if err := c.config.change(func(s *settings) { s.Phone = &Phone{Name: request.Name, TokenHash: hashOf([]byte(token))} }); err != nil {
		c.fail(w, "saving the pairing", err)
		return
	}
	log.Print("paired")
	sendJSON(w, map[string]any{"proof": answer, "token": token, "computer": computerName(), "addresses": ownAddresses()})
}

// sayHello also tells how the backup is doing, for the phone's health page.
func (c *Computer) sayHello(w http.ResponseWriter, _ *http.Request) {
	check := c.config.read().Check
	answer := map[string]any{"checkProblem": check.Problem}
	if !check.At.IsZero() {
		answer["checkedAt"] = check.At.UnixMilli()
	}
	sendJSON(w, answer)
}

func (c *Computer) sendSizes(w http.ResponseWriter, _ *http.Request) {
	sizes, err := c.folder().mediaSizes()
	if err != nil {
		c.fail(w, "listing the files", err)
		return
	}
	sendJSON(w, sizes)
}

func (c *Computer) hasRoom(w http.ResponseWriter, size int64) bool {
	free, err := freeSpace(c.folder().path)
	if err != nil || int64(free) > size+minimumFree {
		return true
	}
	c.setProblem("The drive with the backup is full.")
	http.Error(w, "full", http.StatusInsufficientStorage)
	return false
}

const (
	minimumFree  = 500 << 20
	silenceLimit = 45 * time.Second
)

func (c *Computer) takeMedia(w http.ResponseWriter, r *http.Request) {
	if r.ContentLength < 0 {
		http.Error(w, "size missing", http.StatusLengthRequired)
		return
	}
	done, _ := strconv.Atoi(r.URL.Query().Get("done"))
	total, _ := strconv.Atoi(r.URL.Query().Get("total"))
	if total > 0 { // not for the ones that come right with a message
		c.mutex.Lock()
		c.progress = Progress{Done: done, Total: total, SeenAt: time.Now()}
		c.mutex.Unlock()
	}
	if !c.hasRoom(w, r.ContentLength) {
		return
	}
	if err := c.folder().saveMedia(r.URL.Query().Get("name"), givingUp(w, r.Body), r.ContentLength); err != nil {
		c.fail(w, "saving a file", err)
		return
	}
	c.known.note(r.URL.Query().Get("name"), r.ContentLength)
	if total == 0 {
		c.noteChange()
	}
}

// patient ends a connection that has been silent for a while. Otherwise a phone that left would hold it for many minutes.
type patient struct {
	source     io.Reader
	controller *http.ResponseController
}

func givingUp(w http.ResponseWriter, source io.Reader) io.Reader {
	return patient{source, http.NewResponseController(w)}
}

func (p patient) Read(buffer []byte) (int, error) {
	p.controller.SetReadDeadline(time.Now().Add(silenceLimit))
	return p.source.Read(buffer)
}

func (c *Computer) giveMedia(w http.ResponseWriter, r *http.Request) {
	path, err := c.folder().mediaPath(r.URL.Query().Get("name"))
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	http.ServeFile(w, r, path)
}

// takeMessages reads the new copy before it counts, so a damaged one never takes the place of a good one.
func (c *Computer) takeMessages(w http.ResponseWriter, r *http.Request) {
	date := r.URL.Query().Get("date")
	if r.ContentLength < 0 || !dateFormat.MatchString(date) {
		http.Error(w, "size or date missing", http.StatusBadRequest)
		return
	}
	if !c.hasRoom(w, r.ContentLength) {
		return
	}
	c.saving.Lock()
	defer c.saving.Unlock()
	c.folder().removeUnfinished(time.Now())
	folder := c.folder()
	unfinished := filepath.Join(folder.path, "unfinished.tmp")
	if err := writeAll(unfinished, givingUp(w, r.Body), r.ContentLength, true); err != nil {
		c.fail(w, "saving the messages", err)
		return
	}
	archive, count, err := c.unpack(unfinished)
	if err != nil {
		os.Remove(unfinished)
		c.fail(w, "checking the messages", err)
		return
	}
	c.mutex.RLock()
	lastCount := c.messageCount
	c.mutex.RUnlock()
	isShrunk, err := folder.saveMessages(unfinished, date, count, lastCount)
	if err != nil {
		archive.close()
		c.fail(w, "keeping the messages", err)
		return
	}
	c.show(archive, count)
	c.mutex.Lock()
	c.isShrunk = isShrunk
	c.mutex.Unlock()
	log.Printf("messages saved: %d, before that %d", count, lastCount)
}

func (c *Computer) giveMessages(w http.ResponseWriter, r *http.Request) {
	path := c.folder().copyToRestore(time.Now())
	if path == "" {
		http.Error(w, "nothing saved yet", http.StatusNotFound)
		return
	}
	http.ServeFile(w, r, path)
}

// finish comes after the last file. The pages take a moment, so the phone doesn't wait for them.
func (c *Computer) finish(w http.ResponseWriter, _ *http.Request) {
	if err := c.config.change(func(s *settings) {
		if s.Phone != nil {
			s.Phone.LastBackupAt = time.Now()
		}
	}); err != nil {
		c.fail(w, "noting the backup", err)
		return
	}
	c.mutex.Lock()
	c.progress = Progress{}
	c.problem = ""
	isShrunk := c.isShrunk
	c.mutex.Unlock()
	go c.noteFiles()
	if isShrunk {
		return
	}
	go c.writePages()
}

func (c *Computer) noteFiles() {
	there, err := c.folder().mediaSizes()
	if err == nil {
		err = c.known.addNew(there)
	}
	if err != nil {
		log.Printf("noting the files: %v", err)
	}
}

func (c *Computer) writePages() {
	c.saving.Lock()
	defer c.saving.Unlock()
	started := time.Now()
	if err := c.withArchive(func(archive *Archive) error { return writePages(archive, c.folder()) }); err != nil {
		log.Printf("writing the readable pages: %v", err)
		c.setProblem("The backup is fine, but the readable pages couldn't be written.")
		return
	}
	log.Printf("readable pages written in %s", time.Since(started).Round(time.Millisecond))
}

func (c *Computer) fail(w http.ResponseWriter, what string, err error) {
	log.Printf("%s: %v", what, err)
	http.Error(w, what, http.StatusInternalServerError)
}

func sendJSON(w http.ResponseWriter, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	json.NewEncoder(w).Encode(value)
}
