package main

import (
	"log"
	"runtime"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

const (
	showNormal         = 1
	showMinimized      = 2
	showMaximized      = 3
	returnsToMaximized = 2 // WPF_RESTORETOMAXIMIZED

	placeLookEvery   = 500 * time.Millisecond
	windowComesEvery = 30 * time.Millisecond
	windowComesIn    = 15 * time.Second
)

var (
	getPlacement     = user32.NewProc("GetWindowPlacement")
	setPlacement     = user32.NewProc("SetWindowPlacement")
	getWindowRect    = user32.NewProc("GetWindowRect")
	setThreadScaling = user32.NewProc("SetThreadDpiAwarenessContext")
	// Windows' handle for "this thread counts in real pixels, on every screen".
	realPixels = ^uintptr(3)
)

// WindowPlace is where the window was. The zero value means it was never open.
type WindowPlace struct {
	Left        int32 `json:"left"`
	Top         int32 `json:"top"`
	Right       int32 `json:"right"`
	Bottom      int32 `json:"bottom"`
	IsMaximized bool  `json:"isMaximized"`
}

type screenRect struct{ left, top, right, bottom int32 }

type placement struct {
	size, flags, show uint32
	minimized         point
	maximized         point
	normal            screenRect
}

// Edge remembers sizes by address, and ours is a new one with every start. So this program does the remembering.
type windowKeeper struct {
	config *Config
	opened chan struct{}
}

func newWindowKeeper(config *Config) *windowKeeper {
	return &windowKeeper{config: config, opened: make(chan struct{}, 1)}
}

// pageLoaded says that a window may have come up.
func (k *windowKeeper) pageLoaded() {
	select {
	case k.opened <- struct{}{}:
	default:
	}
}

func (k *windowKeeper) run() {
	runtime.LockOSThread() // the scaling below belongs to the thread
	setThreadScaling.Call(realPixels)
	k.follow(findWindow()) // one left open from before stays where it is
	for range k.opened {
		window := waitForWindow()
		place := k.config.read().Window
		if place == (WindowPlace{}) { // Edge makes a new window as tall as the screen
			place, _ = placeOf(window)
			place.Bottom = min(place.Bottom, place.Top+(place.Right-place.Left)*7/10)
		}
		if window != 0 {
			putWindow(window, place)
		}
		k.follow(window)
	}
}

func waitForWindow() uintptr {
	for start := time.Now(); time.Since(start) < windowComesIn; time.Sleep(windowComesEvery) {
		if window := findWindow(); window != 0 {
			return window
		}
	}
	return 0
}

// follow returns when the window is gone. A place is kept once the window has come to rest there.
func (k *windowKeeper) follow(window uintptr) {
	saved := k.config.read().Window
	last := saved
	save := func() {
		if last == saved {
			return
		}
		if err := k.config.change(func(s *settings) { s.Window = last }); err != nil {
			log.Printf("keeping the window's place: %v", err)
		}
		saved = last
	}
	for {
		place, isThere := placeOf(window)
		if !isThere {
			save()
			return
		}
		if place == last {
			save()
		}
		last = place
		time.Sleep(placeLookEvery)
	}
}

func placeOf(window uintptr) (WindowPlace, bool) {
	now := placement{size: uint32(unsafe.Sizeof(placement{}))}
	if worked, _, _ := getPlacement.Call(window, uintptr(unsafe.Pointer(&now))); worked == 0 {
		return WindowPlace{}, false
	}
	at := now.normal
	if now.show == showNormal { // docked to a side, the placement still holds the place from before
		getWindowRect.Call(window, uintptr(unsafe.Pointer(&at)))
	}
	isMaximized := now.show == showMaximized || now.show == showMinimized && now.flags&returnsToMaximized != 0
	return WindowPlace{at.left, at.top, at.right, at.bottom, isMaximized}, true
}

// putWindow leaves it to Windows to bring back a place on a screen that is gone.
func putWindow(window uintptr, place WindowPlace) {
	wanted := placement{
		size: uint32(unsafe.Sizeof(placement{})), show: showNormal, minimized: point{-1, -1}, maximized: point{-1, -1},
		normal: screenRect{place.Left, place.Top, place.Right, place.Bottom},
	}
	setPlacement.Call(window, uintptr(unsafe.Pointer(&wanted)))
	if place.IsMaximized {
		wanted.show = showMaximized
	}
	setPlacement.Call(window, uintptr(unsafe.Pointer(&wanted))) // again, as moving to a screen with other scaling changes the size
}

var windowSearch struct {
	sync.Mutex
	found uintptr
}

// Made once, as Windows never lets go of a callback.
var lookAtWindow = sync.OnceValue(func() uintptr {
	return windows.NewCallback(func(window windows.HWND, _ uintptr) uintptr {
		class := make([]uint16, 64)
		windows.GetClassName(window, &class[0], int32(len(class)))
		if windows.UTF16ToString(class) != "Chrome_WidgetWin_1" || !windows.IsWindowVisible(window) {
			return 1
		}
		title := make([]uint16, 200)
		windowText.Call(uintptr(window), uintptr(unsafe.Pointer(&title[0])), uintptr(len(title)))
		if !isOurTitle(windows.UTF16ToString(title)) {
			return 1
		}
		windowSearch.found = uintptr(window)
		return 0
	})
})

// findWindow gives 0 when there is none.
func findWindow() uintptr {
	windowSearch.Lock()
	defer windowSearch.Unlock()
	windowSearch.found = 0
	windows.EnumWindows(lookAtWindow(), nil)
	return windowSearch.found
}
