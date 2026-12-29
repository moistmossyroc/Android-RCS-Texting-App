package main

import (
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"sync"
)

const looksFile = "looks.json"

// Contact is someone in the phone's address book, to start a chat with.
type Contact struct {
	Name   string `json:"name"`
	Number string `json:"number"`
	Label  string `json:"label"`
}

type looks struct {
	General  json.RawMessage            `json:"general,omitempty"`
	Chats    map[string]json.RawMessage `json:"chats"`
	Photos   map[string][]byte          `json:"photos"`
	Contacts []Contact                  `json:"contacts"`
}

// Looks remembers the phone's colors, contact photos and contacts, so the window looks right before the phone is there.
type Looks struct {
	path  string
	mutex sync.RWMutex
	now   looks
}

func loadLooks(dataDir string) *Looks {
	kept := &Looks{path: filepath.Join(dataDir, looksFile)}
	if content, err := os.ReadFile(kept.path); err == nil {
		json.Unmarshal(content, &kept.now) // damaged: the phone sends it all again
	}
	return kept
}

// chatLook is what the phone says about one chat. The photo is kept apart, so the window only loads it once.
type chatLook struct {
	Colors json.RawMessage `json:"colors"`
	Photo  string          `json:"photo"`
}

func (l *Looks) take(changes news) error {
	l.mutex.Lock()
	defer l.mutex.Unlock()
	hasChanged := changes.Look != nil || changes.Contacts != nil
	if changes.Look != nil {
		l.now.General = changes.Look
	}
	if changes.Contacts != nil {
		l.now.Contacts = *changes.Contacts
	}
	if changes.IsFull || l.now.Chats == nil {
		l.now.Chats, l.now.Photos = map[string]json.RawMessage{}, map[string][]byte{}
	}
	for _, chat := range changes.Chats {
		id, _ := chat.Chat["id"].(string)
		if id == "" || chat.Look == nil {
			continue
		}
		hasChanged = true
		l.now.Chats[id] = chat.Look.Colors
		delete(l.now.Photos, id)
		if photo, err := base64.StdEncoding.DecodeString(chat.Look.Photo); err == nil && len(photo) > 0 {
			l.now.Photos[id] = photo
		}
	}
	if !hasChanged {
		return nil
	}
	content, err := json.Marshal(l.now)
	if err != nil {
		return err
	}
	return replaceFile(l.path, content)
}

func (l *Looks) forget() {
	l.mutex.Lock()
	defer l.mutex.Unlock()
	l.now = looks{}
	os.Remove(l.path)
}

func (l *Looks) dress(chats []Chat) {
	l.mutex.RLock()
	defer l.mutex.RUnlock()
	for index := range chats {
		chats[index].Look = l.now.Chats[chats[index].ID]
		if photo := l.now.Photos[chats[index].ID]; photo != nil {
			sum := sha256.Sum256(photo)
			chats[index].Photo = hex.EncodeToString(sum[:6])
		}
	}
}

func (l *Looks) showGeneral(w http.ResponseWriter, _ *http.Request) {
	l.mutex.RLock()
	defer l.mutex.RUnlock()
	if l.now.General == nil {
		sendJSON(w, struct{}{})
		return
	}
	sendJSON(w, l.now.General)
}

func (l *Looks) showContacts(w http.ResponseWriter, _ *http.Request) {
	l.mutex.RLock()
	defer l.mutex.RUnlock()
	sendJSON(w, notNil(l.now.Contacts))
}

func (l *Looks) showPhoto(w http.ResponseWriter, r *http.Request) {
	l.mutex.RLock()
	defer l.mutex.RUnlock()
	photo := l.now.Photos[r.URL.Query().Get("chat")]
	if photo == nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "private, max-age=86400")
	w.Write(photo)
}
