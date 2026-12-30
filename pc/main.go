// MMR Messages for the home computer: keeps a copy of everything the phone has, as normal files.
package main

import (
	"flag"
	"fmt"
	"log"
	"net"
	"os"
	"path/filepath"
)

const receivePort = 47820

func main() {
	home, _ := os.UserCacheDir()
	// Not "MMR Messages": that folder belongs to an older program.
	dataDir := flag.String("data", filepath.Join(home, "MMR Messages PC"), "where this program keeps its own settings")
	isHidden := flag.Bool("background", false, "start without opening the window")
	receiveAt := flag.String("listen", fmt.Sprintf(":%d", receivePort), "where the phone connects")
	outsideAt := flag.String("outside", fmt.Sprintf("127.0.0.1:%d", outsidePort), "where a tunnel on this computer brings the phone in from outside")
	flag.Parse()
	if err := run(*dataDir, *receiveAt, *outsideAt, *isHidden); err != nil {
		log.Print(err)
		os.Exit(1)
	}
}

func run(dataDir, receiveAt, outsideAt string, isHidden bool) error {
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return err
	}
	if address, isRunning := runningWindow(dataDir); isRunning {
		if !isHidden {
			if !showOpenWindow() {
				openWindow(address)
			}
		}
		return nil
	}
	logFile, err := os.Create(filepath.Join(dataDir, "log.txt"))
	if err != nil {
		return err
	}
	defer logFile.Close()
	log.SetOutput(logFile) // never message text, names or numbers

	config, err := loadConfig(dataDir)
	if err != nil {
		return fmt.Errorf("reading the settings: %w", err)
	}
	computer := newComputer(config, dataDir)
	computer.clearOutgoing()
	computer.showNewest()

	windowListener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return err
	}
	address, err := announceWindow(dataDir, windowListener.Addr().String())
	if err != nil {
		return err
	}
	computer.window = newWindowKeeper(config)
	go computer.window.run()
	open := func(chatID string) {
		if chatID != "" {
			computer.want(chatID)
		}
		if !showOpenWindow() {
			openWindow(address)
		}
	}
	tray, err := startTray(open, func() { os.Exit(0) })
	if err != nil {
		log.Printf("no icon next to the clock: %v", err)
	} else {
		computer.desktop = tray
		computer.refreshUnread()
		defer tray.remove()
	}
	go computer.checkNowAndThen()
	go computer.receive(receiveAt)
	go computer.receiveFromOutside(outsideAt)
	if !isHidden {
		go openWindow(address)
	}
	return serveWindow(computer, windowListener, address)
}
