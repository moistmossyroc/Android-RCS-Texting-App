package main

import (
	"archive/zip"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

const (
	markerFile     = "mmr-backup.json"
	mediaFolder    = "media"
	replacedFolder = "replaced"
	databaseFile   = "messages.db"
	dailyPrefix    = "messages-"
	keptPrefix     = "kept-"
	keptDays       = 7
	keptAhead      = 30 * 24 * time.Hour
)

var (
	errNoFolder = errors.New("the backup folder can't be reached")
	dailyName   = regexp.MustCompile(`^messages-\d{4}-\d{2}-\d{2}\.zip$`)
	keptName    = regexp.MustCompile(`^kept-\d{4}-\d{2}-\d{2}-\d{6}\.zip$`)
	dateFormat  = regexp.MustCompile(`^\d{4}-\d{2}-\d{2}$`)
	mediaName   = regexp.MustCompile(`^[A-Za-z0-9_-][A-Za-z0-9._-]{0,200}$`)
)

// Folder is laid out like the phone's own backup folder, so the phone can restore from a copy of it too.
type Folder struct{ path string }

// makeFolder uses [picked] itself when it is a backup already, and a new folder inside it otherwise.
func makeFolder(picked string) (Folder, error) {
	if _, err := os.Stat(filepath.Join(picked, markerFile)); err == nil {
		return Folder{picked}, nil
	}
	folder := Folder{filepath.Join(picked, "MMR Messages Backup")}
	if err := os.MkdirAll(filepath.Join(folder.path, mediaFolder), 0o700); err != nil {
		return folder, err
	}
	return folder, os.WriteFile(filepath.Join(folder.path, markerFile), []byte("{\"version\": 1}\n"), 0o600)
}

// check fails while a network drive is away. Without it, a backup would land in an empty folder of the same name.
func (f Folder) check() error {
	if f.path == "" {
		return errNoFolder
	}
	if _, err := os.Stat(filepath.Join(f.path, markerFile)); err != nil {
		return errNoFolder
	}
	return nil
}

func (f Folder) mediaPath(name string) (string, error) {
	if !mediaName.MatchString(name) || strings.HasSuffix(name, ".") || strings.HasSuffix(name, ".part") {
		return "", fmt.Errorf("not a file name we use")
	}
	return filepath.Join(f.path, mediaFolder, name), nil
}

func (f Folder) mediaSizes() (map[string]int64, error) {
	entries, err := os.ReadDir(filepath.Join(f.path, mediaFolder))
	if err != nil {
		return nil, err
	}
	sizes := make(map[string]int64, len(entries))
	for _, entry := range entries {
		if info, err := entry.Info(); err == nil && info.Mode().IsRegular() && !strings.HasSuffix(entry.Name(), ".part") {
			sizes[entry.Name()] = info.Size()
		}
	}
	return sizes, nil
}

// saveMedia only gives the file its name once all of it is there. What had that name is moved aside, never overwritten.
func (f Folder) saveMedia(name string, content io.Reader, size int64) error {
	target, err := f.mediaPath(name)
	if err != nil {
		return err
	}
	// A name of its own, because the phone may try again while a broken connection still holds the first one.
	unfinished := fmt.Sprintf("%s.%d.part", target, time.Now().UnixNano())
	if err := writeAll(unfinished, content, size, false); err != nil {
		return err
	}
	naming.Lock()
	defer naming.Unlock()
	if _, err := os.Stat(target); err == nil {
		aside := filepath.Join(f.path, replacedFolder)
		if err := os.MkdirAll(aside, 0o700); err != nil {
			return err
		}
		if err := os.Rename(target, filepath.Join(aside, time.Now().Format("2006-01-02-150405-")+name)); err != nil {
			return err
		}
	}
	return os.Rename(unfinished, target)
}

var naming sync.Mutex

// removeUnfinished clears what broken connections left behind.
func (f Folder) removeUnfinished(now time.Time) {
	left, _ := filepath.Glob(filepath.Join(f.path, mediaFolder, "*.part"))
	for _, path := range left {
		if info, err := os.Stat(path); err == nil && now.Sub(info.ModTime()) > 24*time.Hour {
			os.Remove(path)
		}
	}
}

// writeAll with [isForced] waits until the drive itself has it. That takes a network drive over a second, so it is only
// for the messages, not for thousands of photos.
func writeAll(path string, content io.Reader, size int64, isForced bool) error {
	file, err := os.Create(path)
	if err != nil {
		return err
	}
	written, err := io.Copy(file, io.LimitReader(content, size))
	if err == nil && written != size {
		err = io.ErrUnexpectedEOF
	}
	if err == nil && isForced {
		err = file.Sync()
	}
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		os.Remove(path)
	}
	return err
}

// saveMessages makes [unfinished] the copy of that day. When it has far fewer messages than the last one, as from a new
// or emptied phone, the last one is put aside for good. The answer says whether that happened.
func (f Folder) saveMessages(unfinished, date string, count, lastCount int) (isShrunk bool, err error) {
	target := filepath.Join(f.path, dailyPrefix+date+".zip")
	if last := f.newestDaily(); last != "" && count < lastCount/2 {
		if err := os.Rename(last, filepath.Join(f.path, keptPrefix+time.Now().Format("2006-01-02-150405")+".zip")); err != nil {
			return false, err
		}
		isShrunk = true
	}
	if err := os.Rename(unfinished, target); err != nil {
		return isShrunk, err
	}
	for _, name := range outdatedCopies(f.names(dailyName)) {
		os.Remove(filepath.Join(f.path, name))
	}
	return isShrunk, nil
}

// outdatedCopies leaves the last days, and one copy of every month for good.
func outdatedCopies(names []string) []string {
	newestFirst := slices.Clone(names)
	slices.Sort(newestFirst)
	slices.Reverse(newestFirst)
	var outdated []string
	seenMonths := map[string]bool{}
	for index, name := range newestFirst {
		month := name[:len(dailyPrefix)+len("2006-01")]
		if index >= keptDays && seenMonths[month] {
			outdated = append(outdated, name)
		}
		seenMonths[month] = true
	}
	return outdated
}

func (f Folder) names(pattern *regexp.Regexp) []string {
	entries, _ := os.ReadDir(f.path)
	var names []string
	for _, entry := range entries {
		if pattern.MatchString(entry.Name()) {
			names = append(names, entry.Name())
		}
	}
	slices.Sort(names)
	return names
}

func (f Folder) newestDaily() string {
	names := f.names(dailyName)
	if len(names) == 0 {
		return ""
	}
	return filepath.Join(f.path, names[len(names)-1])
}

// copyToRestore is the newest one, unless a fuller one was put aside lately: then the phone is probably the new, empty one.
func (f Folder) copyToRestore(now time.Time) string {
	if kept := f.names(keptName); len(kept) > 0 {
		newest := kept[len(kept)-1]
		day, err := time.Parse("2006-01-02", newest[len(keptPrefix):len(keptPrefix)+len("2006-01-02")])
		if err == nil && now.Sub(day) < keptAhead {
			return filepath.Join(f.path, newest)
		}
	}
	return f.newestDaily()
}

// unpackMessages takes the database out of a daily copy.
func unpackMessages(zipPath, target string) error {
	archive, err := zip.OpenReader(zipPath)
	if err != nil {
		return err
	}
	defer archive.Close()
	source, err := archive.Open(databaseFile)
	if err != nil {
		return err
	}
	defer source.Close()
	file, err := os.Create(target)
	if err != nil {
		return err
	}
	_, err = io.Copy(file, source)
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	return err
}
