package main

import (
	"bytes"
	_ "embed"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"log"
	"runtime"
	"strings"
	"sync"
	"unsafe"

	"golang.org/x/sys/windows"
)

//go:embed icon.ico
var iconFile []byte

const (
	windowTitle = "MMR Messages" // the page adds "(3) " in front for unread chats

	trayMessage      = 0x8001 // WM_APP + 1
	leftButtonUp     = 0x0202
	rightButtonUp    = 0x0205
	alertClicked     = 0x0405
	notifyAdd        = 0
	notifyModify     = 1
	notifyDelete     = 2
	flagMessage      = 0x01
	flagIcon         = 0x02
	flagTip          = 0x04
	flagInfo         = 0x10
	infoOwnIcon      = 0x04
	infoLargeIcon    = 0x20
	menuOpen         = 1
	menuQuit         = 2
	menuAnswers      = 0x0100 // TPM_RETURNCMD
	smallIconSize    = 32
	largeIconSize    = 64
	showRestored     = 9
	sharpestDotShare = 0.30
)

var (
	user32             = windows.NewLazySystemDLL("user32.dll")
	shell32            = windows.NewLazySystemDLL("shell32.dll")
	registerClass      = user32.NewProc("RegisterClassExW")
	createWindow       = user32.NewProc("CreateWindowExW")
	defaultProcedure   = user32.NewProc("DefWindowProcW")
	getMessage         = user32.NewProc("GetMessageW")
	dispatchMessage    = user32.NewProc("DispatchMessageW")
	registerMessage    = user32.NewProc("RegisterWindowMessageW")
	createIcon         = user32.NewProc("CreateIconFromResourceEx")
	createMenu         = user32.NewProc("CreatePopupMenu")
	appendMenu         = user32.NewProc("AppendMenuW")
	destroyMenu        = user32.NewProc("DestroyMenu")
	trackMenu          = user32.NewProc("TrackPopupMenu")
	cursorPosition     = user32.NewProc("GetCursorPos")
	setForeground      = user32.NewProc("SetForegroundWindow")
	showWindow         = user32.NewProc("ShowWindow")
	isMinimized        = user32.NewProc("IsIconic")
	windowText         = user32.NewProc("GetWindowTextW")
	changeNotification = shell32.NewProc("Shell_NotifyIconW")
)

type windowClass struct {
	size, style                              uint32
	procedure                                uintptr
	classExtra, windowExtra                  int32
	instance, icon, cursor, background, menu uintptr
	name                                     *uint16
	smallIcon                                uintptr
}

type notifyIcon struct {
	size               uint32
	window             uintptr
	id, flags, message uint32
	icon               uintptr
	tip                [128]uint16
	state, stateMask   uint32
	info               [256]uint16
	version            uint32
	infoTitle          [64]uint16
	infoFlags          uint32
	guid               windows.GUID
	balloonIcon        uintptr
}

type point struct{ x, y int32 }

type threadMessage struct {
	window         uintptr
	message        uint32
	wParam, lParam uintptr
	time           uint32
	at             point
}

// Tray is the icon next to the clock.
type Tray struct {
	open func(chatID string)
	quit func()

	mutex      sync.Mutex
	window     uintptr
	icon       uintptr
	plain, dot uintptr
	large      uintptr
	unread     int
	alertChat  string // whose alert was shown last
}

// startTray comes back once the icon is there. Without one everything else still works.
func startTray(open func(chatID string), quit func()) (*Tray, error) {
	tray := &Tray{open: open, quit: quit}
	picture, err := readIcon()
	if err != nil {
		return nil, err
	}
	tray.plain, tray.dot = makeIcon(shrink(picture, smallIconSize)), makeIcon(withDot(shrink(picture, smallIconSize)))
	tray.large, tray.icon = makeIcon(shrink(picture, largeIconSize)), tray.plain
	started := make(chan error)
	go tray.run(started)
	return tray, <-started
}

// run stays on one thread, because Windows only hands messages to the thread that made the window.
func (t *Tray) run(started chan<- error) {
	runtime.LockOSThread()
	name, _ := windows.UTF16PtrFromString("MMRMessagesTray")
	created, _ := windows.UTF16PtrFromString("TaskbarCreated")
	taskbarCreated, _, _ := registerMessage.Call(uintptr(unsafe.Pointer(created)))
	class := windowClass{name: name}
	class.size = uint32(unsafe.Sizeof(class))
	class.procedure = windows.NewCallback(func(window, message, wParam, lParam uintptr) uintptr {
		switch message {
		case trayMessage:
			switch lParam & 0xFFFF {
			case leftButtonUp:
				go t.open("")
			case alertClicked:
				t.mutex.Lock()
				chatID := t.alertChat
				t.mutex.Unlock()
				go t.open(chatID)
			case rightButtonUp:
				t.showMenu(window)
			}
			return 0
		case taskbarCreated: // Explorer was started again
			t.change(notifyAdd, t.described())
		}
		result, _, _ := defaultProcedure.Call(window, message, wParam, lParam)
		return result
	})
	registerClass.Call(uintptr(unsafe.Pointer(&class)))
	window, _, err := createWindow.Call(0, uintptr(unsafe.Pointer(name)), uintptr(unsafe.Pointer(name)), 0, 0, 0, 0, 0, 0, 0, 0, 0)
	if window == 0 {
		started <- fmt.Errorf("making the tray window: %w", err)
		return
	}
	t.mutex.Lock()
	t.window = window
	t.mutex.Unlock()
	t.change(notifyAdd, t.described())
	started <- nil
	var message threadMessage
	for {
		if result, _, _ := getMessage.Call(uintptr(unsafe.Pointer(&message)), 0, 0, 0); int32(result) <= 0 {
			return
		}
		dispatchMessage.Call(uintptr(unsafe.Pointer(&message)))
	}
}

func (t *Tray) described() notifyIcon {
	t.mutex.Lock()
	defer t.mutex.Unlock()
	about := notifyIcon{window: t.window, id: 1, flags: flagMessage | flagIcon | flagTip, message: trayMessage, icon: t.icon}
	about.size = uint32(unsafe.Sizeof(about))
	tip := windowTitle
	if t.unread > 0 {
		tip = fmt.Sprintf("%s: %d unread", windowTitle, t.unread)
	}
	fill(about.tip[:], tip)
	return about
}

func (t *Tray) change(action uintptr, about notifyIcon) {
	if result, _, _ := changeNotification.Call(action, uintptr(unsafe.Pointer(&about))); result == 0 && action != notifyDelete {
		log.Print("Windows didn't take the change to the icon next to the clock")
	}
}

func (t *Tray) setUnread(count int) {
	t.mutex.Lock()
	if t.unread == count {
		t.mutex.Unlock()
		return
	}
	t.unread, t.icon = count, t.plain
	if count > 0 {
		t.icon = t.dot
	}
	t.mutex.Unlock()
	t.change(notifyModify, t.described())
}

func (t *Tray) alert(title, text, chatID string) {
	if text == "" {
		text = "Photo or file"
	}
	t.mutex.Lock()
	t.alertChat = chatID
	t.mutex.Unlock()
	about := t.described()
	about.flags |= flagInfo
	about.infoFlags = infoOwnIcon | infoLargeIcon
	about.balloonIcon = t.large
	fill(about.infoTitle[:], title)
	fill(about.info[:], text)
	t.change(notifyModify, about)
}

func (t *Tray) remove() { t.change(notifyDelete, t.described()) }

func (t *Tray) showMenu(window uintptr) {
	menu, _, _ := createMenu.Call()
	defer destroyMenu.Call(menu)
	for _, item := range []struct {
		id   uintptr
		text string
	}{{menuOpen, "Open"}, {menuQuit, "Quit (no alerts or backups until it is started again)"}} {
		text, _ := windows.UTF16PtrFromString(item.text)
		appendMenu.Call(menu, 0, item.id, uintptr(unsafe.Pointer(text)))
	}
	var at point
	cursorPosition.Call(uintptr(unsafe.Pointer(&at)))
	setForeground.Call(window) // otherwise the menu stays open when the user clicks elsewhere
	picked, _, _ := trackMenu.Call(menu, menuAnswers, uintptr(at.x), uintptr(at.y), 0, window, 0)
	switch picked {
	case menuOpen:
		go t.open("")
	case menuQuit:
		t.remove()
		go t.quit()
	}
}

// fill cuts [text] where it doesn't fit, never in the middle of an emoji.
func fill(target []uint16, text string) {
	room := len(target) - 1
	for _, letter := range strings.ReplaceAll(text, "\x00", "") {
		encoded := windows.StringToUTF16(string(letter))
		encoded = encoded[:len(encoded)-1]
		if len(encoded) > room {
			return
		}
		copy(target[len(target)-1-room:], encoded)
		room -= len(encoded)
	}
}

// showOpenWindow brings the window to the front if there is one.
func showOpenWindow() bool {
	var found uintptr
	callback := windows.NewCallback(func(window windows.HWND, _ uintptr) uintptr {
		class := make([]uint16, 64)
		windows.GetClassName(window, &class[0], int32(len(class)))
		title := make([]uint16, 200)
		windowText.Call(uintptr(window), uintptr(unsafe.Pointer(&title[0])), uintptr(len(title)))
		if windows.UTF16ToString(class) == "Chrome_WidgetWin_1" && isOurTitle(windows.UTF16ToString(title)) && windows.IsWindowVisible(window) {
			found = uintptr(window)
			return 0
		}
		return 1
	})
	windows.EnumWindows(callback, nil)
	if found == 0 {
		return false
	}
	if minimized, _, _ := isMinimized.Call(found); minimized != 0 {
		showWindow.Call(found, showRestored)
	}
	setForeground.Call(found)
	return true
}

// isOurTitle also knows the title with the number of unread chats in front.
func isOurTitle(title string) bool {
	if number, rest, hasNumber := strings.Cut(title, ") "); hasNumber && strings.HasPrefix(number, "(") {
		title = rest
	}
	return title == windowTitle
}

// readIcon takes the picture out of the icon file, which holds a single PNG.
func readIcon() (image.Image, error) {
	start := bytes.Index(iconFile, []byte("\x89PNG"))
	if start < 0 {
		return nil, fmt.Errorf("no picture in the icon")
	}
	return png.Decode(bytes.NewReader(iconFile[start:]))
}

// shrink takes the average of the pixels that become one.
func shrink(picture image.Image, size int) *image.NRGBA {
	bounds := picture.Bounds()
	small := image.NewNRGBA(image.Rect(0, 0, size, size))
	step := bounds.Dx() / size
	for y := range size {
		for x := range size {
			var red, green, blue, alpha uint32
			for down := range step {
				for right := range step {
					r, g, b, a := picture.At(bounds.Min.X+x*step+right, bounds.Min.Y+y*step+down).RGBA()
					red, green, blue, alpha = red+r>>8, green+g>>8, blue+b>>8, alpha+a>>8
				}
			}
			count := uint32(step * step)
			small.Set(x, y, color.RGBA{uint8(red / count), uint8(green / count), uint8(blue / count), uint8(alpha / count)})
		}
	}
	return small
}

// withDot marks that something is unread.
func withDot(picture *image.NRGBA) *image.NRGBA {
	size := picture.Bounds().Dx()
	radius := float64(size) * sharpestDotShare
	center := float64(size) - radius
	for y := range size {
		for x := range size {
			right, down := float64(x)+0.5-center, float64(y)+0.5-center
			if right*right+down*down <= radius*radius {
				picture.Set(x, y, color.NRGBA{229, 57, 53, 255})
			}
		}
	}
	return picture
}

func makeIcon(picture *image.NRGBA) uintptr {
	var content bytes.Buffer
	if err := png.Encode(&content, picture); err != nil {
		return 0
	}
	size := uintptr(picture.Bounds().Dx())
	icon, _, _ := createIcon.Call(uintptr(unsafe.Pointer(&content.Bytes()[0])), uintptr(content.Len()), 1, 0x00030000, size, size, 0)
	return icon
}
