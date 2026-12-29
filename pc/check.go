package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math/rand/v2"
	"os"
	"path/filepath"
	"sync"
	"time"
)

const (
	knownFilesFile = "known-files.json"
	checkEvery     = 30 * 24 * time.Hour
	filesToRead    = 100
)

// Check is how the last look at the backup went.
type Check struct {
	At       time.Time `json:"at"`
	Problem  string    `json:"problem"`
	Files    int       `json:"files"`
	Messages int       `json:"messages"`
}

// KnownFiles remembers every file that was ever saved, so one that got lost is noticed.
type KnownFiles struct {
	path  string
	mutex sync.Mutex
	sizes map[string]int64
}

func loadKnownFiles(dataDir string) *KnownFiles {
	known := &KnownFiles{path: filepath.Join(dataDir, knownFilesFile), sizes: map[string]int64{}}
	if content, err := os.ReadFile(known.path); err == nil {
		json.Unmarshal(content, &known.sizes)
	}
	return known
}

func (k *KnownFiles) note(name string, size int64) {
	k.mutex.Lock()
	defer k.mutex.Unlock()
	k.sizes[name] = size
}

// addNew never changes a size it has: then a file that was cut short would look right.
func (k *KnownFiles) addNew(there map[string]int64) error {
	k.mutex.Lock()
	defer k.mutex.Unlock()
	for name, size := range there {
		if _, isKnown := k.sizes[name]; !isKnown {
			k.sizes[name] = size
		}
	}
	return k.save()
}

func (k *KnownFiles) save() error {
	content, err := json.Marshal(k.sizes)
	if err != nil {
		return err
	}
	return replaceFile(k.path, content)
}

func (k *KnownFiles) lost(there map[string]int64) (lost []string) {
	k.mutex.Lock()
	defer k.mutex.Unlock()
	for name, size := range k.sizes {
		if found, isThere := there[name]; !isThere || found != size {
			lost = append(lost, name)
		}
	}
	return lost
}

// startOver takes what is there now as all there is, once the user knows about the rest.
func (k *KnownFiles) startOver(there map[string]int64) error {
	k.mutex.Lock()
	defer k.mutex.Unlock()
	k.sizes = map[string]int64{}
	for name, size := range there {
		k.sizes[name] = size
	}
	return k.save()
}

// checkNowAndThen looks at the backup once a month, when nothing else is going on.
func (c *Computer) checkNowAndThen() {
	time.Sleep(2 * time.Minute)
	for {
		now := c.config.read()
		c.mutex.RLock()
		isReceiving := time.Since(c.progress.SeenAt) < time.Minute
		c.mutex.RUnlock()
		hasBackup := now.Phone != nil && !now.Phone.LastBackupAt.IsZero()
		if hasBackup && !isReceiving && time.Since(now.Check.At) > checkEvery && c.folder().check() == nil {
			c.checkBackup()
		}
		time.Sleep(time.Hour)
	}
}

func (c *Computer) checkBackup() error {
	if !c.checking.TryLock() {
		return nil
	}
	defer c.checking.Unlock()
	c.saving.Lock() // a backup coming in would look like something is missing
	result := c.lookAtBackup()
	c.saving.Unlock()
	log.Printf("backup checked: %d files, %d messages, fine: %t", result.Files, result.Messages, result.Problem == "")
	if result.Problem != "" {
		c.alert("Your backup needs a look", result.Problem, "")
	}
	return c.config.change(func(s *settings) { s.Check = result })
}

func (c *Computer) lookAtBackup() Check {
	result := Check{At: time.Now()}
	folder := c.folder()
	if err := folder.check(); err != nil {
		result.Problem = "The backup folder can't be reached. Is the drive connected?"
		return result
	}
	newest := folder.newestDaily()
	if newest == "" {
		result.Problem = "There is no copy of the messages in the backup folder."
		return result
	}
	count, err := c.testMessages(newest)
	if err != nil {
		log.Printf("checking the messages in the backup: %v", err)
		result.Problem = "The newest copy of your messages is damaged. Back up again on the phone: Settings > Backup > Back Up to It Now."
		return result
	}
	result.Messages = count
	there, err := folder.mediaSizes()
	if err != nil {
		result.Problem = "The photos and files in the backup can't be listed."
		return result
	}
	result.Files = len(there)
	if err := c.known.addNew(there); err != nil {
		log.Printf("noting the files: %v", err)
	}
	if lost := c.known.lost(there); len(lost) > 0 {
		result.Problem = fmt.Sprintf("%d photos or files are gone from the backup or damaged. The next backup brings back those your phone still has.", len(lost))
		return result
	}
	if unreadable := readSome(folder, there); unreadable > 0 {
		result.Problem = fmt.Sprintf("%d of %d tested files can't be read. The drive may be failing.", unreadable, min(filesToRead, len(there)))
	}
	return result
}

func (c *Computer) testMessages(zipPath string) (int, error) {
	archive, count, err := c.unpack(zipPath)
	if err != nil {
		return 0, err
	}
	defer archive.close()
	var answer string
	if err := archive.db.QueryRow("PRAGMA quick_check(1)").Scan(&answer); err != nil {
		return 0, err
	}
	if answer != "ok" {
		return 0, errors.New("the database is damaged")
	}
	return count, nil
}

// readSome reads different files each time. All of them would take a network drive too long.
func readSome(folder Folder, there map[string]int64) (unreadable int) {
	names := make([]string, 0, len(there))
	for name := range there {
		names = append(names, name)
	}
	rand.Shuffle(len(names), func(i, j int) { names[i], names[j] = names[j], names[i] })
	for _, name := range names[:min(filesToRead, len(names))] {
		file, err := os.Open(filepath.Join(folder.path, mediaFolder, name))
		if err == nil {
			_, err = io.Copy(io.Discard, file)
			file.Close()
		}
		if err != nil {
			unreadable++
		}
	}
	return unreadable
}

// acceptLoss is for when the user knows that some files are gone.
func (c *Computer) acceptLoss() error {
	there, err := c.folder().mediaSizes()
	if err != nil {
		return err
	}
	if err := c.known.startOver(there); err != nil {
		return err
	}
	return c.config.change(func(s *settings) { s.Check.Problem = "" })
}
