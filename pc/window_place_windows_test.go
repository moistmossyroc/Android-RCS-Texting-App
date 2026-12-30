package main

import (
	"runtime"
	"testing"
	"unsafe"

	"golang.org/x/sys/windows"
)

func TestTheWindowComesBackWhereItWas(t *testing.T) {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	class, _ := windows.UTF16PtrFromString("Static")
	title, _ := windows.UTF16PtrFromString("place test")
	const plainWindow = 0x00CF0000 // WS_OVERLAPPEDWINDOW
	open := func() uintptr {
		window, _, err := createWindow.Call(0, uintptr(unsafe.Pointer(class)), uintptr(unsafe.Pointer(title)), plainWindow, 10, 10, 300, 200, 0, 0, 0, 0)
		if window == 0 {
			t.Fatal(err)
		}
		return window
	}
	close := func(window uintptr) { user32.NewProc("DestroyWindow").Call(window) }
	config, err := loadConfig(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	for _, place := range []WindowPlace{{120, 90, 820, 590, false}, {150, 110, 900, 640, true}} {
		window := open()
		putWindow(window, place)
		if got, isThere := placeOf(window); !isThere || got != place {
			t.Errorf("%v, wanted %v", got, place)
		}
		const minimize = 6
		showWindow.Call(window, minimize)
		if got, _ := placeOf(window); got.IsMaximized != place.IsMaximized {
			t.Errorf("minimized: %v, wanted %v", got, place)
		}
		close(window)
		if _, isThere := placeOf(window); isThere {
			t.Error("a closed window has no place")
		}
	}
	if err := config.change(func(s *settings) { s.Window = WindowPlace{1, 2, 3, 4, true} }); err != nil {
		t.Fatal(err)
	}
	if again, err := loadConfig(config.path[:len(config.path)-len("config.json")]); err != nil || again.read().Window != (WindowPlace{1, 2, 3, 4, true}) {
		t.Errorf("not kept: %v", err)
	}
}
