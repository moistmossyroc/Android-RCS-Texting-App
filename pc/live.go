package main

import (
	"compress/gzip"
	"database/sql"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"maps"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"
)

const (
	lineHeldFor   = 4 * time.Minute
	largestNews   = 64 << 20
	lineGoneAfter = 20 * time.Second
)

type row map[string]any

// news is what changed on the phone since the last time, as rows of its own tables. With [IsFull] it is everything
// since [Since], so whatever else is here from that time was deleted.
type news struct {
	Copy      int64         `json:"copy"`
	IsFull    bool          `json:"isFull"`
	Since     int64         `json:"since"`
	Chats     []chatNews    `json:"chats"`
	Messages  []messageNews `json:"messages"`
	Gone      []string      `json:"gone"`
	GoneChats []string      `json:"goneChats"`
	Alerts    []string      `json:"alerts"` // messages worth an alert

	Look     json.RawMessage `json:"look"`     // the general colors, only when they changed
	Contacts *[]Contact      `json:"contacts"` // all of them, only when they changed
}

type chatNews struct {
	Chat    row       `json:"chat"`
	Options row       `json:"options"`
	Extras  row       `json:"extras"`
	Look    *chatLook `json:"look"`
}

type messageNews struct {
	Message row    `json:"message"`
	Files   []row  `json:"files"`
	ReplyTo string `json:"replyTo"`
}

// waitForReplies is the line the phone keeps open. It answers when there is something to send, and now and then anyway.
func (c *Computer) waitForReplies(w http.ResponseWriter, r *http.Request) {
	c.countLine(1)
	defer c.countLine(-1)
	query := r.URL.Query()
	can, _ := strconv.Atoi(query.Get("can"))
	c.mutex.Lock()
	c.phoneCan = can
	c.mutex.Unlock()
	c.settle(query)
	busy := strings.Split(query.Get("busy"), ",")
	timeout := time.NewTimer(lineHeldFor)
	defer timeout.Stop()
	for {
		offered, changed := c.replies.offer(time.Now(), can < canDoAll, busy)
		copied := c.shownCopy()
		if len(offered) > 0 || query.Get("copy") != fmt.Sprint(copied) {
			sendJSON(w, map[string]any{"copy": copied, "replies": offered})
			return
		}
		select {
		case <-changed:
		case <-timeout.C:
			sendJSON(w, map[string]any{"copy": copied, "replies": offered})
			return
		case <-r.Context().Done():
			return
		}
	}
}

// noteSettled is for what took the phone longer, like a new chat, so the line didn't wait for it.
func (c *Computer) noteSettled(w http.ResponseWriter, r *http.Request) {
	c.settle(r.URL.Query())
	c.noteChange()
	sendJSON(w, struct{}{})
}

func (c *Computer) settle(query url.Values) {
	placed := map[string]string{}
	json.Unmarshal([]byte(query.Get("placed")), &placed)
	c.mutex.Lock()
	maps.Copy(c.placed, placed)
	c.mutex.Unlock()
	c.removeOutgoing(c.replies.settle(strings.Split(query.Get("taken"), ","), strings.Split(query.Get("refused"), ","))...)
}

func (c *Computer) countLine(change int) {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	c.openLines += change
	c.lineSeenAt = time.Now()
}

// takeNews puts what is new into the copy that the window shows. The backups themselves only come from full backups.
func (c *Computer) takeNews(w http.ResponseWriter, r *http.Request) {
	var changes news
	var body io.Reader = givingUp(w, r.Body)
	if r.Header.Get("Content-Encoding") == "gzip" {
		unpacked, err := gzip.NewReader(body)
		if err != nil {
			http.Error(w, "unreadable", http.StatusBadRequest)
			return
		}
		body = unpacked
	}
	decoder := json.NewDecoder(io.LimitReader(body, largestNews))
	decoder.UseNumber() // times would lose their last digits
	if err := decoder.Decode(&changes); err != nil {
		http.Error(w, "unreadable", http.StatusBadRequest)
		return
	}
	if changes.Copy != c.shownCopy() {
		http.Error(w, "another copy is shown", http.StatusConflict)
		return
	}
	var toAlert []string
	if err := c.withArchive(func(archive *Archive) (err error) {
		if toAlert, err = archive.unknown(changes.Alerts); err != nil {
			return err
		}
		return archive.apply(changes)
	}); err != nil {
		c.fail(w, "adding what is new", err)
		return
	}
	if err := c.looks.take(changes); err != nil {
		log.Printf("keeping the phone's colors: %v", err)
	}
	c.noteChange()
	c.refreshUnread()
	c.alertFor(toAlert)
	sendJSON(w, map[string]any{"missing": c.missingFiles(changes.Messages)})
}

func (c *Computer) missingFiles(messages []messageNews) []string {
	missing := []string{}
	for _, message := range messages {
		for _, file := range message.Files {
			name, _ := file["path"].(string)
			if path, err := c.folder().mediaPath(name); err == nil {
				if _, err := os.Stat(path); os.IsNotExist(err) && !c.keepOutgoing(name) {
					missing = append(missing, name)
				}
			}
		}
	}
	return missing
}

func (a *Archive) apply(changes news) error {
	change, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer change.Rollback()
	columns := map[string][]string{}
	for _, table := range []string{"conversations", "chat_options", "chat_extras", "messages", "attachments"} {
		if columns[table], err = columnsOf(change, table); err != nil {
			return err
		}
	}
	// The first problem stops everything, so nothing is half there.
	run := func(statement string, values ...any) {
		if err == nil {
			_, err = change.Exec(statement, values...)
		}
	}
	put := func(table string, values row) {
		if len(values) == 0 {
			return
		}
		var names, marks []string
		var given []any
		for _, column := range columns[table] {
			if value, isThere := values[column]; isThere {
				names, marks, given = append(names, column), append(marks, "?"), append(given, plain(value))
			}
		}
		run("INSERT OR REPLACE INTO "+table+"("+strings.Join(names, ",")+") VALUES("+strings.Join(marks, ",")+")", given...)
	}
	forget := func(id any) {
		run("DELETE FROM attachments WHERE message_id = ?", id)
		run("DELETE FROM replies WHERE id = ?", id)
		run("DELETE FROM messages WHERE id = ?", id)
	}
	if changes.IsFull {
		run("DELETE FROM attachments WHERE message_id IN (SELECT id FROM messages WHERE sent_at >= ?)", changes.Since)
		run("DELETE FROM replies WHERE id IN (SELECT id FROM messages WHERE sent_at >= ?)", changes.Since)
		run("DELETE FROM messages WHERE sent_at >= ?", changes.Since)
		run("DELETE FROM conversations")
	}
	for _, id := range changes.Gone {
		forget(id)
	}
	for _, id := range changes.GoneChats {
		run("DELETE FROM conversations WHERE id = ?", id)
	}
	for _, chat := range changes.Chats {
		put("conversations", chat.Chat)
		put("chat_options", chat.Options)
		put("chat_extras", chat.Extras)
	}
	for _, message := range changes.Messages {
		forget(plain(message.Message["id"]))
		put("messages", message.Message)
		for _, file := range message.Files {
			put("attachments", file)
		}
		if message.ReplyTo != "" {
			run("INSERT OR REPLACE INTO replies(id, reply_to) VALUES(?, ?)", plain(message.Message["id"]), message.ReplyTo)
		}
	}
	if err != nil {
		return err
	}
	return change.Commit()
}

// columnsOf also keeps names that came from the phone out of the statements.
func columnsOf(change *sql.Tx, table string) ([]string, error) {
	rows, err := change.Query("SELECT name FROM pragma_table_info(?)", table)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var names []string
	for rows.Next() {
		var name string
		if err := rows.Scan(&name); err != nil {
			return nil, err
		}
		names = append(names, name)
	}
	return names, rows.Err()
}

func plain(value any) any {
	if number, isNumber := value.(json.Number); isNumber {
		if whole, err := number.Int64(); err == nil {
			return whole
		}
	}
	return value
}

func (c *Computer) shownCopy() int64 {
	c.mutex.RLock()
	defer c.mutex.RUnlock()
	return c.copyID
}

// noteChange makes the window look again.
func (c *Computer) noteChange() {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	c.changes++
}

type writtenReply struct {
	Chat    string         `json:"chat"`
	People  []string       `json:"people"`
	Text    string         `json:"text"`
	ReplyTo string         `json:"replyTo"`
	Files   []OutgoingFile `json:"files"`
}

func (r writtenReply) isRight() bool {
	hasContent := strings.TrimSpace(r.Text) != "" || len(r.Files) > 0
	return (r.Chat != "" || len(r.People) > 0) && hasContent && len(r.Text) <= longestReply && len(r.Files) <= mostFiles
}

func (c *Computer) writeReply(w http.ResponseWriter, r *http.Request) {
	var reply writtenReply
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 100_000)).Decode(&reply) != nil || !reply.isRight() {
		http.Error(w, "This message is empty or too long.", http.StatusBadRequest)
		return
	}
	c.replies.add(Reply{Kind: kindText, ChatID: reply.Chat, People: reply.People, Text: reply.Text, ReplyTo: reply.ReplyTo, Files: reply.Files}, time.Now())
	sendJSON(w, c.state())
}

func (c *Computer) retryReply(id string) error {
	if failed := c.replies.remove(id); failed != nil {
		c.replies.add(*failed, time.Now())
	}
	return nil
}

func (c *Computer) removeReply(id string) error {
	if failed := c.replies.remove(id); failed != nil {
		c.removeOutgoing(*failed)
	}
	return nil
}

func (c *Computer) react(w http.ResponseWriter, r *http.Request) {
	var reaction struct{ Chat, Message, Emoji string }
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&reaction) != nil || reaction.Chat == "" || reaction.Message == "" || reaction.Emoji == "" {
		http.Error(w, "That can't be sent.", http.StatusBadRequest)
		return
	}
	c.replies.add(Reply{Kind: kindReact, ChatID: reaction.Chat, Message: reaction.Message, Emoji: reaction.Emoji}, time.Now())
	sendJSON(w, c.state())
}

// readChat clears a chat here at once, and on the phone as soon as it hears of it.
func (c *Computer) readChat(chatID string) error {
	var upTo int64
	err := c.withArchive(func(archive *Archive) (err error) { upTo, err = archive.markRead(chatID); return err })
	if err != nil || upTo == 0 {
		return err
	}
	c.replies.add(Reply{Kind: kindRead, ChatID: chatID, UpTo: upTo}, time.Now())
	c.noteChange()
	c.refreshUnread()
	return nil
}
