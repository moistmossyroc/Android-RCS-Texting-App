package main

import (
	"database/sql"
	"encoding/json"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

// What the phone hides, this computer hides too: locked and blocked chats, and the trash.
const (
	chatName    = "COALESCE(NULLIF(o.custom_name, ''), c.name)"
	visibleChat = `c.id NOT LIKE 'trash:%' AND COALESCE(o.is_blocked, 0) = 0
		AND c.id NOT IN (SELECT conversation_id FROM chat_extras WHERE is_private = 1)`
	chatTables    = "conversations c LEFT JOIN chat_options o ON o.conversation_id = c.id"
	messageFields = "m.id, m.conversation_id, m.sent_at, m.text, m.sender_name, m.is_incoming, m.is_system, m.is_rcs, m.status, m.reactions, m.sim_id"
)

var statusLabels = map[string]string{
	"SCHEDULED": "Scheduled", "QUEUED": "Waiting to send", "SENDING": "Sending", "SENT": "Sent", "DELIVERED": "Delivered",
	"READ": "Read", "FAILED": "Not sent", "NO_SIM": "Not sent", "NEEDS_SMS": "Waiting", "NOT_SENT": "Not sent",
	"SENT_EACH": "Sent to each person separately",
}

type Chat struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	IsGroup  bool   `json:"isGroup"`
	IsRcs    bool   `json:"isRcs"`
	IsPinned bool   `json:"isPinned"`
	LastAt   int64  `json:"lastAt"`
	Preview  string `json:"preview"`
	IsUnread bool   `json:"isUnread"`
	IsMuted  bool   `json:"isMuted"`
	IsClosed bool   `json:"isClosed"` // nothing can be sent there

	Look  json.RawMessage `json:"look,omitempty"`  // the phone's colors for it
	Photo string          `json:"photo,omitempty"` // changes with the contact's photo
}

type File struct {
	Path string `json:"path"` // empty while the phone doesn't have it either
	Mime string `json:"mime"`
	Name string `json:"name"`
	Size int64  `json:"size"`
}

func (f File) Kind() string { kind, _, _ := strings.Cut(f.Mime, "/"); return kind }

type Reaction struct {
	Emoji  string `json:"emoji"`
	Count  string `json:"count"`
	IsMine bool   `json:"isMine"`
}

type Quote struct {
	Sender string `json:"sender"`
	Text   string `json:"text"`
}

type Message struct {
	ID         string     `json:"id"`
	ChatID     string     `json:"chatId"`
	ChatName   string     `json:"chatName,omitempty"` // only in search results
	SentAt     int64      `json:"sentAt"`
	Text       string     `json:"text"`
	Sender     string     `json:"sender"`
	IsIncoming bool       `json:"isIncoming"`
	IsSystem   bool       `json:"isSystem"`
	SimID      int        `json:"simId"`
	IsGroup    bool       `json:"-"` // only for alerts
	IsRcs      bool       `json:"isRcs"`
	Status     string     `json:"status"`
	Reactions  []Reaction `json:"reactions"`
	Files      []File     `json:"files"`
	Quote      *Quote     `json:"quote,omitempty"`
}

func (m Message) Time() time.Time { return time.UnixMilli(m.SentAt) }

// Archive is one copy of the phone's messages. What is new on the phone is added to it, but never to the backups.
type Archive struct {
	db   *sql.DB
	path string
}

func openArchive(path string) (*Archive, int, error) {
	address := url.URL{Scheme: "file", Path: "/" + filepath.ToSlash(path), RawQuery: "mode=rw&_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)&_pragma=synchronous(OFF)"}
	db, err := sql.Open("sqlite", address.String())
	if err != nil {
		return nil, 0, err
	}
	var count int
	if err := db.QueryRow("SELECT COUNT(*) FROM messages").Scan(&count); err != nil {
		db.Close()
		return nil, 0, err
	}
	return &Archive{db, path}, count, nil
}

func (a *Archive) close() {
	a.db.Close()
	for _, ending := range []string{"", "-wal", "-shm"} {
		os.Remove(a.path + ending)
	}
}

func (a *Archive) chats() ([]Chat, error) {
	rows, err := a.db.Query("SELECT c.id, " + chatName + ", c.is_group, c.is_rcs, COALESCE(o.is_pinned, 0), c.last_message_at, c.preview, COALESCE(c.is_unread, 0), COALESCE(o.is_muted, 0), COALESCE(c.is_read_only, 0) FROM " +
		chatTables + " WHERE " + visibleChat + " ORDER BY COALESCE(o.is_pinned, 0) DESC, c.last_message_at DESC")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	chats := []Chat{}
	for rows.Next() {
		var chat Chat
		if err := rows.Scan(&chat.ID, &chat.Name, &chat.IsGroup, &chat.IsRcs, &chat.IsPinned, &chat.LastAt, &chat.Preview, &chat.IsUnread, &chat.IsMuted, &chat.IsClosed); err != nil {
			return nil, err
		}
		chats = append(chats, chat)
	}
	return chats, rows.Err()
}

// messages gives the [limit] messages before a point, oldest first. The id settles which comes first at the same time.
func (a *Archive) messages(chatID string, before int64, beforeID string, limit int) ([]Message, error) {
	found, err := a.readMessages("SELECT "+messageFields+", '' FROM messages m JOIN "+strings.Replace(chatTables, "conversations c", "conversations c ON c.id = m.conversation_id", 1)+
		" WHERE m.conversation_id = ? AND "+visibleChat+" AND (m.sent_at < ? OR (m.sent_at = ? AND m.id < ?)) ORDER BY m.sent_at DESC, m.id DESC LIMIT ?",
		chatID, before, before, beforeID, limit)
	for left, right := 0, len(found)-1; left < right; left, right = left+1, right-1 {
		found[left], found[right] = found[right], found[left]
	}
	return found, err
}

// search looks in the messages, and in the words the phone read in pictures.
func (a *Archive) search(words string, limit int) ([]Message, error) {
	var conditions []string
	var values []any
	for _, word := range strings.Fields(words) {
		pattern := "%" + strings.NewReplacer(`\`, `\\`, "%", `\%`, "_", `\_`).Replace(word) + "%"
		conditions = append(conditions, `(m.text LIKE ? ESCAPE '\' OR EXISTS (SELECT 1 FROM file_texts t WHERE t.message_id = m.id AND t.text LIKE ? ESCAPE '\'))`)
		values = append(values, pattern, pattern)
	}
	if len(conditions) == 0 {
		return []Message{}, nil
	}
	return a.readMessages("SELECT "+messageFields+", "+chatName+" FROM messages m JOIN "+strings.Replace(chatTables, "conversations c", "conversations c ON c.id = m.conversation_id", 1)+
		" WHERE "+visibleChat+" AND m.is_system = 0 AND "+strings.Join(conditions, " AND ")+" ORDER BY m.sent_at DESC LIMIT ?", append(values, limit)...)
}

func (a *Archive) readMessages(query string, values ...any) ([]Message, error) {
	rows, err := a.db.Query(query, values...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	found := []Message{}
	for rows.Next() {
		var message Message
		var reactions string
		if err := rows.Scan(&message.ID, &message.ChatID, &message.SentAt, &message.Text, &message.Sender, &message.IsIncoming, &message.IsSystem,
			&message.IsRcs, &message.Status, &reactions, &message.SimID, &message.ChatName); err != nil {
			return nil, err
		}
		message.Status, message.Reactions = statusLabels[message.Status], readReactions(reactions)
		found = append(found, message)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	return found, a.addDetails(found)
}

// readReactions reads the phone's "emoji|count|isMine;...".
func readReactions(stored string) []Reaction {
	reactions := []Reaction{}
	for _, entry := range strings.Split(stored, ";") {
		if parts := strings.Split(entry, "|"); len(parts) == 3 {
			reactions = append(reactions, Reaction{Emoji: parts[0], Count: parts[1], IsMine: parts[2] == "true"})
		}
	}
	return reactions
}

func (a *Archive) addDetails(messages []Message) error {
	files, err := a.db.Prepare("SELECT path, mime, name, size FROM attachments WHERE message_id = ? ORDER BY position")
	if err != nil {
		return err
	}
	defer files.Close()
	quotes, err := a.db.Prepare("SELECT m.sender_name, m.is_incoming, substr(m.text, 1, 200) FROM replies r JOIN messages m ON m.id = r.reply_to WHERE r.id = ?")
	if err != nil {
		return err
	}
	defer quotes.Close()
	for index := range messages {
		message := &messages[index]
		message.Files = []File{}
		rows, err := files.Query(message.ID)
		if err != nil {
			return err
		}
		for rows.Next() {
			var file File
			if err := rows.Scan(&file.Path, &file.Mime, &file.Name, &file.Size); err != nil {
				rows.Close()
				return err
			}
			message.Files = append(message.Files, file)
		}
		rows.Close()
		var quote Quote
		var isIncoming bool
		switch err := quotes.QueryRow(message.ID).Scan(&quote.Sender, &isIncoming, &quote.Text); err {
		case nil:
			if !isIncoming {
				quote.Sender = "You"
			}
			if quote.Text == "" {
				quote.Text = "Photo or file"
			}
			message.Quote = &quote
		case sql.ErrNoRows:
		default:
			return err
		}
	}
	return nil
}

func (a *Archive) unreadChats() (count int, err error) {
	return count, a.db.QueryRow("SELECT COUNT(*) FROM " + chatTables + " WHERE c.is_unread = 1 AND " + visibleChat).Scan(&count)
}

// markRead tells up to when it was read, or 0 when nothing was unread.
func (a *Archive) markRead(chatID string) (upTo int64, err error) {
	err = a.db.QueryRow("SELECT c.last_message_at FROM "+chatTables+" WHERE c.is_unread = 1 AND c.id = ? AND "+visibleChat, chatID).Scan(&upTo)
	if err == sql.ErrNoRows {
		return 0, nil
	}
	if err == nil {
		_, err = a.db.Exec("UPDATE conversations SET is_unread = 0 WHERE id = ?", chatID)
	}
	return upTo, err
}

// unknown leaves out the messages that are here already, so nothing rings twice.
func (a *Archive) unknown(ids []string) ([]string, error) {
	var missing []string
	for _, id := range ids {
		var count int
		if err := a.db.QueryRow("SELECT COUNT(*) FROM messages WHERE id = ?", id).Scan(&count); err != nil {
			return nil, err
		}
		if count == 0 {
			missing = append(missing, id)
		}
	}
	return missing, nil
}

// toAlert is nil for a message that isn't shown here.
func (a *Archive) toAlert(id string) (*Message, string, error) {
	var message Message
	var name string
	err := a.db.QueryRow("SELECT m.conversation_id, m.text, m.sender_name, c.is_group, "+chatName+" FROM messages m JOIN "+
		strings.Replace(chatTables, "conversations c", "conversations c ON c.id = m.conversation_id", 1)+" WHERE m.id = ? AND "+visibleChat, id).
		Scan(&message.ChatID, &message.Text, &message.Sender, &message.IsGroup, &name)
	if err == sql.ErrNoRows {
		return nil, "", nil
	}
	return &message, name, err
}
