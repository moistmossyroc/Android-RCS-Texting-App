package main

import (
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
)

const (
	outgoingFolder = "outgoing"
	largestFile    = 100 << 20 // what RCS takes
	mostFiles      = 10
)

var (
	outgoingID = regexp.MustCompile(`^[0-9a-f]{16}$`)
	fileEnding = regexp.MustCompile(`^\.[a-z0-9]{1,5}$`)
)

// OutgoingFile was picked in the window. It waits in this program's own folder until the phone has fetched it.
type OutgoingFile struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	Mime string `json:"mime"`
	Size int64  `json:"size"`
	Path string `json:"path"` // its name on the phone, set once the message is written
}

// namedFor gives the same names each time, so a file that is fetched twice is still one file.
func namedFor(replyID string, files []OutgoingFile) []OutgoingFile {
	named := slices.Clone(files)
	for index := range named {
		ending := strings.ToLower(filepath.Ext(named[index].Name))
		if !fileEnding.MatchString(ending) {
			ending = ""
		}
		named[index].Path = fmt.Sprintf("sent-%s-%d%s", replyID, index, ending)
	}
	return named
}

func (c *Computer) outgoingPath(id string) (string, error) {
	if !outgoingID.MatchString(id) {
		return "", errors.New("not a file of ours")
	}
	return filepath.Join(c.dataDir, outgoingFolder, id), nil
}

// clearOutgoing at the start: what was waiting is only remembered while the program runs.
func (c *Computer) clearOutgoing() { os.RemoveAll(filepath.Join(c.dataDir, outgoingFolder)) }

func (c *Computer) removeOutgoing(replies ...Reply) {
	for _, reply := range replies {
		for _, file := range reply.Files {
			if path, err := c.outgoingPath(file.ID); err == nil {
				os.Remove(path)
			}
		}
	}
}

// attach takes a file from the window.
func (c *Computer) attach(w http.ResponseWriter, r *http.Request) {
	if r.ContentLength <= 0 || r.ContentLength > largestFile {
		http.Error(w, "A file can have up to 100 MB, and it can't be empty.", http.StatusBadRequest)
		return
	}
	file := OutgoingFile{ID: newToken()[:16], Name: filepath.Base(r.URL.Query().Get("name")), Mime: r.URL.Query().Get("mime"), Size: r.ContentLength}
	path, err := c.outgoingPath(file.ID)
	if err == nil {
		err = os.MkdirAll(filepath.Dir(path), 0o700)
	}
	if err == nil {
		err = writeAll(path, r.Body, r.ContentLength, false)
	}
	if err != nil {
		c.fail(w, "keeping a file to send", err)
		return
	}
	if file.Mime == "" {
		file.Mime = mimeOf(path)
	}
	sendJSON(w, file)
}

func mimeOf(path string) string {
	file, err := os.Open(path)
	if err != nil {
		return "application/octet-stream"
	}
	defer file.Close()
	start := make([]byte, 512)
	length, _ := io.ReadFull(file, start)
	kind, _, _ := strings.Cut(http.DetectContentType(start[:length]), ";")
	return kind
}

// giveOutgoing hands the phone a file it was told about.
func (c *Computer) giveOutgoing(w http.ResponseWriter, r *http.Request) {
	c.countLine(0)
	file, isWaiting := c.replies.file(r.URL.Query().Get("file"))
	path, err := c.outgoingPath(file.ID)
	if !isWaiting || err != nil {
		http.NotFound(w, r)
		return
	}
	http.ServeFile(w, r, path)
}

// keepOutgoing puts a file that came from here into the backup itself, so the phone doesn't send it back.
func (c *Computer) keepOutgoing(name string) bool {
	waiting, isOurs := c.replies.file(name)
	path, err := c.outgoingPath(waiting.ID)
	if !isOurs || err != nil {
		return false
	}
	file, err := os.Open(path)
	if err != nil {
		return false
	}
	defer file.Close()
	return c.folder().saveMedia(name, file, waiting.Size) == nil
}
