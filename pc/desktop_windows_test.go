package main

import (
	"testing"

	"golang.org/x/sys/windows"
)

func TestTitlesOfOurWindow(t *testing.T) {
	for title, isOurs := range map[string]bool{"MMR Messages": true, "(12) MMR Messages": true, "MMR Messages - Microsoft Edge": false, "Notes (1) MMR Messages": false, "": false} {
		if isOurTitle(title) != isOurs {
			t.Errorf("%q", title)
		}
	}
}

func TestLongAlertsAreCutBetweenLetters(t *testing.T) {
	target := make([]uint16, 5)
	fill(target, "abc\U0001F600")
	if got := windows.UTF16ToString(target); got != "abc" {
		t.Errorf("%q", got)
	}
	target = make([]uint16, 6)
	fill(target, "abc\U0001F600d")
	if got := windows.UTF16ToString(target); got != "abc\U0001F600" {
		t.Errorf("%q", got)
	}
}

func TestTheIconCanBeDrawn(t *testing.T) {
	picture, err := readIcon()
	if err != nil {
		t.Fatal(err)
	}
	if makeIcon(withDot(shrink(picture, smallIconSize))) == 0 {
		t.Error("Windows doesn't take it")
	}
}
