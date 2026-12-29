package main

import (
	"slices"
	"sync"
	"time"
)

const (
	// A reply that the phone gets later than this no longer goes out: an old answer can do more harm than none.
	replyLimit   = 10 * time.Minute
	longestReply = 10_000
)

// Reply is a message written here, until the phone has it.
type Reply struct {
	ID       string `json:"id"`
	ChatID   string `json:"chatId"`
	Text     string `json:"text"`
	SentAt   int64  `json:"sentAt"`
	IsFailed bool   `json:"isFailed"`

	writtenAt time.Time
	isOffered bool // the phone may have it already, so only the phone can say how it went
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

func (r *Replies) add(chatID, text string, now time.Time) {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	r.waiting = append(r.waiting, Reply{ID: "pc" + newToken()[:16], ChatID: chatID, Text: text, SentAt: now.UnixMilli(), writtenAt: now})
	r.wake()
}

// expire has to be called with the mutex held.
func (r *Replies) expire(now time.Time) {
	for index := range r.waiting {
		if reply := &r.waiting[index]; !reply.isOffered && now.Sub(reply.writtenAt) > replyLimit {
			reply.IsFailed = true
		}
	}
}

func (r *Replies) all(now time.Time) []Reply {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	r.expire(now)
	return append([]Reply{}, r.waiting...)
}

type offeredReply struct {
	ID     string `json:"id"`
	ChatID string `json:"chat"`
	Text   string `json:"text"`
	AgeMs  int64  `json:"age"`
}

// offer gives the phone what it hasn't confirmed yet, also when it was offered before: the answer may have got lost.
func (r *Replies) offer(now time.Time) (offered []offeredReply, changed <-chan struct{}) {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	r.expire(now)
	offered = []offeredReply{}
	for index := range r.waiting {
		if reply := &r.waiting[index]; !reply.IsFailed {
			reply.isOffered = true
			offered = append(offered, offeredReply{reply.ID, reply.ChatID, reply.Text, now.Sub(reply.writtenAt).Milliseconds()})
		}
	}
	return offered, r.changed
}

// settle notes what the phone took, and what it didn't want.
func (r *Replies) settle(taken, refused []string) {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	r.waiting = slices.DeleteFunc(r.waiting, func(reply Reply) bool { return slices.Contains(taken, reply.ID) })
	for index := range r.waiting {
		if slices.Contains(refused, r.waiting[index].ID) {
			r.waiting[index].IsFailed = true
		}
	}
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
