package main

import (
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

const (
	startupKey  = `Software\Microsoft\Windows\CurrentVersion\Run`
	startupName = "MMR Messages"
)

func hidden(name string, arguments ...string) *exec.Cmd {
	command := exec.Command(name, arguments...)
	command.SysProcAttr = &syscall.SysProcAttr{CreationFlags: windows.CREATE_NO_WINDOW}
	return command
}

// openWindow shows the page in a window of its own with Edge, which every Windows has, or in the usual browser.
func openWindow(address string) {
	for _, base := range []string{os.Getenv("ProgramFiles(x86)"), os.Getenv("ProgramFiles")} {
		edge := filepath.Join(base, `Microsoft\Edge\Application\msedge.exe`)
		if _, err := os.Stat(edge); err == nil && exec.Command(edge, "--app="+address, "--window-size=1180,820").Start() == nil {
			return
		}
	}
	hidden("rundll32", "url.dll,FileProtocolHandler", address).Start()
}

func openFolder(path string) { exec.Command("explorer.exe", path).Start() }

// pickFolder shows Windows' own folder window. Empty when the user closes it.
func pickFolder() (string, error) {
	const script = `[Console]::OutputEncoding = [Text.Encoding]::UTF8
Add-Type -AssemblyName System.Windows.Forms
$owner = New-Object System.Windows.Forms.Form -Property @{TopMost = $true; ShowInTaskbar = $false}
$window = New-Object System.Windows.Forms.FolderBrowserDialog -Property @{Description = 'Where should the backup go?'; ShowNewFolderButton = $true}
if ($window.ShowDialog($owner) -eq 'OK') { [Console]::Out.Write($window.SelectedPath) }`
	output, err := hidden("powershell", "-NoProfile", "-STA", "-Command", script).Output()
	return strings.TrimSpace(string(output)), err
}

func freeSpace(path string) (uint64, error) {
	name, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return 0, err
	}
	var free uint64
	return free, windows.GetDiskFreeSpaceEx(name, (*uint64)(unsafe.Pointer(&free)), nil, nil)
}

func startsWithWindows() bool {
	key, err := registry.OpenKey(registry.CURRENT_USER, startupKey, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer key.Close()
	_, _, err = key.GetStringValue(startupName)
	return err == nil
}

func setStartsWithWindows(isOn bool) error {
	key, err := registry.OpenKey(registry.CURRENT_USER, startupKey, registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer key.Close()
	if !isOn {
		if err := key.DeleteValue(startupName); err != nil && !errors.Is(err, registry.ErrNotExist) {
			return err
		}
		return nil
	}
	program, err := os.Executable()
	if err != nil {
		return err
	}
	return key.SetStringValue(startupName, `"`+program+`" -background`)
}
