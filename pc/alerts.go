package main

import (
	"log"
	"time"
)

// What an alert on this computer shows. Stored by name.
const (
	alertsWithText = ""
	alertsWithName = "name"
	alertsOff      = "off"
)

// Desktop is the part of Windows outside the window: the icon next to the clock and the alerts above it.
type Desktop interface {
	alert(title, text, chatID string)
	setUnread(count int)
}

// Wanted is the chat whose alert was clicked. [Count] grows, so the window knows it is a new wish.
type Wanted struct {
	ChatID string `json:"chatId"`
	Count  int    `json:"count"`
}

func (c *Computer) alert(title, text, chatID string) {
	if c.desktop != nil {
		c.desktop.alert(title, text, chatID)
	}
}

// want makes the window open a chat.
func (c *Computer) want(chatID string) {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	c.wanted = Wanted{chatID, c.wanted.Count + 1}
}

// noteLooking remembers which chat the user has in front of them, so it doesn't ring for that one.
func (c *Computer) noteLooking(chatID string) {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	c.lookingAt, c.lookedAt = chatID, time.Now()
}

func (c *Computer) isLookingAt(chatID string) bool {
	c.mutex.RLock()
	defer c.mutex.RUnlock()
	return c.lookingAt == chatID && time.Since(c.lookedAt) < 5*time.Second
}

// alertFor shows what the phone found worth an alert. Which that is, the phone knows best: it has the mute, spam and
// quiet settings.
func (c *Computer) alertFor(ids []string) {
	way := c.config.read().Alerts
	if way == alertsOff || len(ids) == 0 {
		return
	}
	c.withArchive(func(archive *Archive) error {
		for _, id := range ids {
			message, chatName, err := archive.toAlert(id)
			if err != nil {
				log.Printf("reading what to alert for: %v", err)
				return nil
			}
			if message == nil || c.isLookingAt(message.ChatID) {
				continue
			}
			text := message.Text
			if message.IsGroup && message.Sender != "" {
				text = message.Sender + ": " + text
			}
			if way == alertsWithName {
				text = "New message"
			}
			c.alert(chatName, text, message.ChatID)
		}
		return nil
	})
}

// refreshUnread keeps the number on the icon right.
func (c *Computer) refreshUnread() {
	count := 0
	c.withArchive(func(archive *Archive) (err error) { count, err = archive.unreadChats(); return err })
	c.mutex.Lock()
	c.unread = count
	c.mutex.Unlock()
	if c.desktop != nil {
		c.desktop.setUnread(count)
	}
}
