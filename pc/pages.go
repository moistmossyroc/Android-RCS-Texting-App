package main

import (
	"bytes"
	"crypto/sha256"
	_ "embed"
	"encoding/json"
	"errors"
	"html/template"
	"math"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

const (
	pagesFolder = "Chats"
	pagesIndex  = ".pages.json"
	everything  = math.MaxInt32
)

//go:embed web/page.html
var pageSource string

var pageTemplate = template.Must(template.New("page").Funcs(template.FuncMap{
	"day":   func(m Message) string { return m.Time().Format("Monday, January 2, 2006") },
	"clock": func(m Message) string { return m.Time().Format("3:04 PM") },
	"exact": func(m Message) string { return m.Time().Format("Jan 2, 2006, 3:04:05 PM") },
}).Parse(pageSource))

type yearPage struct {
	Chat     Chat
	Year     int
	Years    []int // newest first
	Messages []Message
}

// StartsDay is true for the first message of each day.
func (p yearPage) StartsDay(index int) bool {
	if index == 0 {
		return true
	}
	return p.Messages[index].Time().Format(time.DateOnly) != p.Messages[index-1].Time().Format(time.DateOnly)
}

var unsafeInNames = regexp.MustCompile(`[<>:"/\\|?*\x00-\x1f]+`)
var reservedNames = regexp.MustCompile(`(?i)^(con|prn|aux|nul|com\d|lpt\d)(\..*)?$`)

// folderName turns a chat's name into one Windows accepts.
func folderName(name string) string {
	cleaned := []rune(strings.Join(strings.Fields(unsafeInNames.ReplaceAllString(name, " ")), " "))
	if len(cleaned) > 80 {
		cleaned = cleaned[:80]
	}
	result := strings.Trim(string(cleaned), ". ")
	if result == "" || reservedNames.MatchString(result) {
		return strings.TrimSpace("Chat " + result)
	}
	return result
}

// chooseFolderNames gives every chat a folder of its own, and keeps the ones it has where the name still fits.
func chooseFolderNames(chats []Chat, before map[string]string) map[string]string {
	chosen := map[string]string{}
	taken := map[string]bool{}
	for _, chat := range chats {
		old, name := before[chat.ID], folderName(chat.Name)
		if old != "" && (old == name || strings.HasPrefix(old, name+" (")) && !taken[strings.ToLower(old)] {
			chosen[chat.ID] = old
			taken[strings.ToLower(old)] = true
		}
	}
	for _, chat := range chats {
		if chosen[chat.ID] != "" {
			continue
		}
		name := folderName(chat.Name)
		free := name
		for number := 2; taken[strings.ToLower(free)]; number++ {
			free = name + " (" + strconv.Itoa(number) + ")"
		}
		chosen[chat.ID] = free
		taken[strings.ToLower(free)] = true
	}
	return chosen
}

// writePages keeps a page per chat and year that any browser opens, without this program. Pages of chats that are gone
// or locked on the phone go too; the daily and monthly copies still have the messages.
func writePages(archive *Archive, folder Folder) error {
	if err := folder.check(); err != nil {
		return err
	}
	root := filepath.Join(folder.path, pagesFolder)
	if err := os.MkdirAll(root, 0o700); err != nil {
		return err
	}
	chats, err := archive.chats()
	if err != nil {
		return err
	}
	indexPath := filepath.Join(root, pagesIndex)
	before := map[string]string{}
	if content, err := os.ReadFile(indexPath); err == nil {
		if err := json.Unmarshal(content, &before); err != nil {
			return err
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return err
	}
	names := chooseFolderNames(chats, before)
	kept := map[string]bool{}
	for _, name := range names {
		kept[strings.ToLower(name)] = true
	}
	for _, name := range before {
		if !kept[strings.ToLower(name)] {
			if err := removePages(filepath.Join(root, name)); err != nil {
				return err
			}
		}
	}
	// Written first: a run that breaks off must not leave folders nobody knows about.
	content, err := json.MarshalIndent(names, "", "  ")
	if err != nil {
		return err
	}
	if err := replaceFile(indexPath, content); err != nil {
		return err
	}
	for _, chat := range chats {
		if err := writeChat(archive, chat, filepath.Join(root, names[chat.ID])); err != nil {
			return err
		}
	}
	return nil
}

func writeChat(archive *Archive, chat Chat, folder string) error {
	messages, err := archive.messages(chat.ID, math.MaxInt64, "", everything)
	if err != nil || len(messages) == 0 {
		return err
	}
	if err := os.MkdirAll(folder, 0o700); err != nil {
		return err
	}
	byYear := map[int][]Message{}
	var years []int
	for _, message := range messages {
		year := message.Time().Year()
		if byYear[year] == nil {
			years = append([]int{year}, years...)
		}
		byYear[year] = append(byYear[year], message)
	}
	wanted := map[string]bool{}
	for _, year := range years {
		var page bytes.Buffer
		if err := pageTemplate.Execute(&page, yearPage{chat, year, years, byYear[year]}); err != nil {
			return err
		}
		name := strconv.Itoa(year) + ".html"
		wanted[name] = true
		if err := writeIfChanged(filepath.Join(folder, name), page.Bytes()); err != nil {
			return err
		}
	}
	return removeOtherYears(folder, wanted)
}

func writeIfChanged(path string, content []byte) error {
	if old, err := os.ReadFile(path); err == nil && sha256.Sum256(old) == sha256.Sum256(content) {
		return nil
	}
	return replaceFile(path, content)
}

var yearFile = regexp.MustCompile(`^\d{1,4}\.html$`)

// removeOtherYears only touches pages this program writes.
func removeOtherYears(folder string, wanted map[string]bool) error {
	entries, err := os.ReadDir(folder)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	for _, entry := range entries {
		if yearFile.MatchString(entry.Name()) && !wanted[entry.Name()] {
			if err := os.Remove(filepath.Join(folder, entry.Name())); err != nil {
				return err
			}
		}
	}
	return nil
}

func removePages(folder string) error {
	if err := removeOtherYears(folder, nil); err != nil {
		return err
	}
	os.Remove(folder) // stays when the user put something in it
	return nil
}
