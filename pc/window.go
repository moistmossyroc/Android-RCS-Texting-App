package main

import (
	"embed"
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"log"
	"maps"
	"math"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

//go:embed web/index.html web/app.js web/app.css web/icon.svg
var webFiles embed.FS

const (
	windowFile  = "window.json"
	pageSize    = 80
	searchLimit = 200
)

// announceWindow writes down where the window is, for when the program is started a second time. The secret in the
// address keeps websites and other Windows users out.
func announceWindow(dataDir, host string) (string, error) {
	address := "http://" + host + "/" + newToken() + "/"
	content, err := json.Marshal(address)
	if err != nil {
		return "", err
	}
	return address, replaceFile(filepath.Join(dataDir, windowFile), content)
}

func runningWindow(dataDir string) (string, bool) {
	content, err := os.ReadFile(filepath.Join(dataDir, windowFile))
	var address string
	if err != nil || json.Unmarshal(content, &address) != nil {
		return "", false
	}
	response, err := (&http.Client{Timeout: 2 * time.Second}).Get(address + "api/state")
	if err != nil {
		return "", false
	}
	response.Body.Close()
	return address, response.StatusCode == http.StatusOK
}

func serveWindow(c *Computer, listener net.Listener, address string) error {
	secret := strings.TrimPrefix(address, "http://"+listener.Addr().String())
	routes := c.windowRoutes()
	guarded := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// The name check stops a website that points its own name at this computer.
		if r.Host != listener.Addr().String() || !strings.HasPrefix(r.URL.Path, secret) || (r.Method != http.MethodGet && r.Header.Get("X-Window") == "") {
			http.NotFound(w, r)
			return
		}
		headers := w.Header()
		headers.Set("Referrer-Policy", "no-referrer")
		headers.Set("X-Content-Type-Options", "nosniff")
		headers.Set("X-Frame-Options", "DENY")
		headers.Set("Cache-Control", "no-store")
		headers.Set("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' blob: data:")
		http.StripPrefix(strings.TrimSuffix(secret, "/"), routes).ServeHTTP(w, r)
	})
	return (&http.Server{Handler: guarded, ReadHeaderTimeout: 10 * time.Second}).Serve(listener)
}

func (c *Computer) windowRoutes() http.Handler {
	routes := http.NewServeMux()
	files, err := fs.Sub(webFiles, "web")
	if err != nil {
		panic(err) // the files are part of the program
	}
	pages := http.FileServerFS(files)
	routes.HandleFunc("GET /", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/" && c.window != nil {
			c.window.pageLoaded()
		}
		pages.ServeHTTP(w, r)
	})
	routes.HandleFunc("GET /api/state", func(w http.ResponseWriter, r *http.Request) {
		c.noteLooking(r.URL.Query().Get("looking"))
		sendJSON(w, c.state())
	})
	routes.HandleFunc("GET /api/look", c.looks.showGeneral)
	routes.HandleFunc("GET /api/contacts", c.looks.showContacts)
	routes.HandleFunc("GET /photo", c.looks.showPhoto)
	routes.HandleFunc("GET /api/chats", c.showChats)
	routes.HandleFunc("GET /api/messages", c.showMessages)
	routes.HandleFunc("GET /api/search", c.showFound)
	routes.HandleFunc("GET /media/{name}", c.showMedia)
	routes.HandleFunc("POST /api/pair", func(w http.ResponseWriter, _ *http.Request) { c.pairing.start(time.Now()); sendJSON(w, c.state()) })
	routes.HandleFunc("POST /api/stop-pairing", func(w http.ResponseWriter, _ *http.Request) { c.pairing.stop(); sendJSON(w, c.state()) })
	routes.HandleFunc("POST /api/unpair", c.change(func(string) error { return c.unpair() }))
	routes.HandleFunc("POST /api/reply", c.writeReply)
	routes.HandleFunc("POST /api/reply-again", c.change(c.retryReply))
	routes.HandleFunc("POST /api/reply-remove", c.change(c.removeReply))
	routes.HandleFunc("POST /api/attach", c.attach)
	routes.HandleFunc("POST /api/react", c.react)
	routes.HandleFunc("POST /api/read", c.change(c.readChat))
	routes.HandleFunc("POST /api/alerts", c.change(func(way string) error { return c.config.change(func(s *settings) { s.Alerts = way }) }))
	routes.HandleFunc("POST /api/check", c.change(func(string) error { return c.checkBackup() }))
	routes.HandleFunc("POST /api/accept-loss", c.change(func(string) error { return c.acceptLoss() }))
	routes.HandleFunc("POST /api/pick-folder", c.change(func(string) error { return c.pickFolder() }))
	routes.HandleFunc("POST /api/open-folder", c.change(func(string) error { openFolder(c.folder().path); return nil }))
	routes.HandleFunc("POST /api/startup", c.change(func(value string) error { return setStartsWithWindows(value == "on") }))
	return routes
}

func (c *Computer) change(edit func(value string) error) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		value, _ := io.ReadAll(io.LimitReader(r.Body, 300))
		if err := edit(string(value)); err != nil {
			log.Printf("%s: %v", r.URL.Path, err)
			http.Error(w, "That didn't work.", http.StatusInternalServerError)
			return
		}
		sendJSON(w, c.state())
	}
}

func (c *Computer) unpair() error {
	c.looks.forget()
	return c.config.change(func(s *settings) { s.Phone = nil })
}

func (c *Computer) pickFolder() error {
	picked, err := pickFolder()
	if err != nil || picked == "" {
		return err
	}
	c.saving.Lock()
	defer c.saving.Unlock()
	folder, err := makeFolder(picked)
	if err != nil {
		return err
	}
	if err := c.config.change(func(s *settings) { s.Folder = folder.path }); err != nil {
		return err
	}
	c.setProblem("")
	c.showNewest()
	return nil
}

type windowState struct {
	Computer       string   `json:"computer"`
	Addresses      []string `json:"addresses"`
	Folder         string   `json:"folder"`
	IsFolderThere  bool     `json:"isFolderThere"`
	FreeBytes      uint64   `json:"freeBytes"`
	Phone          string   `json:"phone"`
	LastBackupAt   int64    `json:"lastBackupAt"`
	Messages       int      `json:"messages"`
	Code           string   `json:"code"`
	Progress       Progress `json:"progress"`
	Problem        string   `json:"problem"`
	StartsByItself bool     `json:"startsByItself"`
	Changes        int      `json:"changes"`
	IsPhoneHere    bool     `json:"isPhoneHere"`
	HadPhone       bool     `json:"hadPhone"` // replying was used since the program started
	Replies        []Reply  `json:"replies"`

	CanDoAll     bool              `json:"canDoAll"` // the phone's version knows more than plain texts
	Placed       map[string]string `json:"placed"`
	Wanted       Wanted            `json:"wanted"`
	Unread       int               `json:"unread"`
	Alerts       string            `json:"alerts"`
	CheckedAt    int64             `json:"checkedAt"`
	CheckedFiles int               `json:"checkedFiles"`
	CheckProblem string            `json:"checkProblem"`
}

func (c *Computer) state() windowState {
	now := c.config.read()
	state := windowState{
		Computer: computerName(), Addresses: ownAddresses(), Folder: now.Folder, IsFolderThere: c.folder().check() == nil,
		Code: c.pairing.open(time.Now()), StartsByItself: startsWithWindows(), Replies: c.replies.all(time.Now()),
		Alerts: now.Alerts, CheckedFiles: now.Check.Files, CheckProblem: now.Check.Problem,
	}
	if !now.Check.At.IsZero() {
		state.CheckedAt = now.Check.At.UnixMilli()
	}
	if state.IsFolderThere {
		state.FreeBytes, _ = freeSpace(now.Folder)
	}
	if now.Phone != nil {
		state.Phone = now.Phone.Name
		if !now.Phone.LastBackupAt.IsZero() {
			state.LastBackupAt = now.Phone.LastBackupAt.UnixMilli()
		}
	}
	c.mutex.RLock()
	defer c.mutex.RUnlock()
	state.Messages, state.Problem = c.messageCount, c.problem
	state.Progress = c.progress
	state.Changes = c.changes
	state.CanDoAll, state.Placed, state.Wanted, state.Unread = c.phoneCan >= canDoAll, maps.Clone(c.placed), c.wanted, c.unread
	state.HadPhone = !c.lineSeenAt.IsZero()
	state.IsPhoneHere = c.openLines > 0 || time.Since(c.lineSeenAt) < lineGoneAfter
	state.Progress.IsPaused = time.Since(c.progress.SeenAt) > time.Minute
	return state
}

func (c *Computer) answer(w http.ResponseWriter, read func(*Archive) (any, error)) {
	var result any = []struct{}{}
	err := c.withArchive(func(archive *Archive) (err error) { result, err = read(archive); return err })
	if err != nil {
		c.fail(w, "reading the messages", err)
		return
	}
	sendJSON(w, result)
}

func (c *Computer) showChats(w http.ResponseWriter, _ *http.Request) {
	c.answer(w, func(archive *Archive) (any, error) {
		chats, err := archive.chats()
		c.looks.dress(chats)
		return chats, err
	})
}

func (c *Computer) showMessages(w http.ResponseWriter, r *http.Request) {
	query := r.URL.Query()
	before, err := strconv.ParseInt(query.Get("before"), 10, 64)
	if err != nil {
		before = math.MaxInt64
	}
	c.answer(w, func(archive *Archive) (any, error) {
		return archive.messages(query.Get("chat"), before, query.Get("beforeId"), pageSize)
	})
}

func (c *Computer) showFound(w http.ResponseWriter, r *http.Request) {
	c.answer(w, func(archive *Archive) (any, error) { return archive.search(r.URL.Query().Get("words"), searchLimit) })
}

// showMedia never lets a file that came in a message run as a page of this window.
func (c *Computer) showMedia(w http.ResponseWriter, r *http.Request) {
	path, err := c.folder().mediaPath(r.PathValue("name"))
	if err != nil {
		http.NotFound(w, r)
		return
	}
	if _, err := os.Stat(path); errors.Is(err, os.ErrNotExist) {
		http.NotFound(w, r)
		return
	}
	switch strings.ToLower(filepath.Ext(path)) {
	case ".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".mp4", ".webm", ".3gp", ".mov", ".m4a", ".mp3", ".aac", ".amr", ".ogg", ".wav":
	default:
		w.Header().Set("Content-Disposition", "attachment")
	}
	w.Header().Set("Content-Security-Policy", "sandbox")
	w.Header().Set("Cache-Control", "private, max-age=86400")
	http.ServeFile(w, r, path)
}
