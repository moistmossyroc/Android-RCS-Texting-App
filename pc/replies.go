package main

import (
	"slices"
	"sync"
	"time"
)

const (
	// A reply that the phone gets later than this no longer goes out: an old answer can do more harm than none.
	replyLimit   = 10 * time.Minute
	readLimit    = 24 * time.Hour
	longestReply = 10_000

	kindText  = "text"
	kindReact = "react"
	kindRead  = "read"
)

// Reply is something done here that the phone has to do for real, until the phone has done it. Mostly a message.
type Reply struct {
	ID       string         `json:"id"`
	Kind     string         `json:"kind"`
	ChatID   string         `json:"chatId"` // empty for a new chat with [People]
	People   []string       `json:"people,omitempty"`
	Text     string         `json:"text"`
	ReplyTo  string         `json:"replyTo,omitempty"`
	Files    []OutgoingFile `json:"files,omitempty"`
	Message  string         `json:"message,omitempty"` // the one that gets the reaction
	Emoji    string         `json:"emoji,omitempty"`
	UpTo     int64          `json:"-"` // read until this time, so what came later stays unread
	SentAt   int64          `json:"sentAt"`
	IsFailed bool           `json:"isFailed"`

	writtenAt time.Time
	isOffered bool // the phone may have it already, so only the phone can say how it went
}

// isPlain is what a phone with version 0.41 understands. It would take anything else for an empty message.
func (r *Reply) isPlain() bool {
	return r.Kind == kindText && r.ChatID != "" && r.ReplyTo == "" && len(r.Files) == 0
}

// Replies holds what waits for the phone. [changed] is closed, and replaced, each time something happens.
type Replies struct {
	mutex   sync.Mutex
	waiting []Reply
	changed chan struct{}
}

func newReplies() *Replies { return &Replies{changed: make(chan struct{})} }

// wake has to be called with the mutex held.
func (r *Replies) wake() {
	close(r.changed)
	r.changed = make(chan struct{})
}

func (r *Replies) wakeAll() {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	r.wake()
}

// add gives [reply] an id of its own. Its files get the names they will have on the phone and in the backup.
func (r *Replies) add(reply Reply, now time.Time) {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	reply.ID, reply.SentAt, reply.writtenAt, reply.IsFailed, reply.isOffered = "pc"+newToken()[:16], now.UnixMilli(), now, false, false
	reply.Files = namedFor(reply.ID, reply.Files)
	if reply.Kind == kindRead {
		r.waiting = slices.DeleteFunc(r.waiting, func(old Reply) bool { return old.Kind == kindRead && old.ChatID == reply.ChatID })
	}
	r.waiting = append(r.waiting, reply)
	r.wake()
}

// expire has to be called with the mutex held.
func (r *Replies) expire(now time.Time) {
	r.waiting = slices.DeleteFunc(r.waiting, func(reply Reply) bool { return reply.Kind == kindRead && now.Sub(reply.writtenAt) > readLimit })
	for index := range r.waiting {
		if reply := &r.waiting[index]; reply.Kind != kindRead && !reply.isOffered && now.Sub(reply.writtenAt) > replyLimit {
			reply.IsFailed = true
		}
	}
}

// all is what the window shows.
func (r *Replies) all(now time.Time) []Reply {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	r.expire(now)
	return slices.DeleteFunc(append([]Reply{}, r.waiting...), func(reply Reply) bool { return reply.Kind == kindRead })
}

type offeredReply struct {
	ID      string         `json:"id"`
	Kind    string         `json:"kind"`
	ChatID  string         `json:"chat"`
	People  []string       `json:"people"`
	Text    string         `json:"text"`
	ReplyTo string         `json:"replyTo"`
	Files   []OutgoingFile `json:"files"`
	Message string         `json:"message"`
	Emoji   string         `json:"emoji"`
	UpTo    int64          `json:"upTo"`
	AgeMs   int64          `json:"age"`
}

// offer gives the phone what it hasn't confirmed yet, also when it was offered before: the answer may have got lost.
// Not what it is still [busy] with.
func (r *Replies) offer(now time.Time, onlyPlain bool, busy []string) (offered []offeredReply, changed <-chan struct{}) {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	r.expire(now)
	offered = []offeredReply{}
	for index := range r.waiting {
		if reply := &r.waiting[index]; !reply.IsFailed && (reply.isPlain() || !onlyPlain) && !slices.Contains(busy, reply.ID) {
			reply.isOffered = true
			offered = append(offered, offeredReply{reply.ID, reply.Kind, reply.ChatID, notNil(reply.People), reply.Text, reply.ReplyTo, notNil(reply.Files),
				reply.Message, reply.Emoji, reply.UpTo, now.Sub(reply.writtenAt).Milliseconds()})
		}
	}
	return offered, r.changed
}

// notNil because an empty list reads as null in JSON otherwise.
func notNil[T any](list []T) []T {
	if list == nil {
		return []T{}
	}
	return list
}

// settle notes what the phone took, and what it didn't want. The answer is what is over, so its files can go.
func (r *Replies) settle(taken, refused []string) (done []Reply) {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	r.waiting = slices.DeleteFunc(r.waiting, func(reply Reply) bool {
		isDone := slices.Contains(taken, reply.ID) || reply.Kind == kindRead && slices.Contains(refused, reply.ID)
		if isDone {
			done = append(done, reply)
		}
		return isDone
	})
	for index := range r.waiting {
		if slices.Contains(refused, r.waiting[index].ID) {
			r.waiting[index].IsFailed = true
		}
	}
	return done
}

// remove only takes away what surely never went out. The answer is what it was.
func (r *Replies) remove(id string) *Reply {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	for index, reply := range r.waiting {
		if reply.ID == id && reply.IsFailed {
			r.waiting = slices.Delete(r.waiting, index, index+1)
			return &reply
		}
	}
	return nil
}

// file finds one that is still on its way, by the name it has on the phone.
func (r *Replies) file(path string) (OutgoingFile, bool) {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	for _, reply := range r.waiting {
		for _, file := range reply.Files {
			if file.Path == path {
				return file, true
			}
		}
	}
	return OutgoingFile{}, false
}
