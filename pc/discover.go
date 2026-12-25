package main

import (
	"fmt"
	"net"
	"os"
)

const (
	findQuestion = "MMR-FIND-1"
	findAnswer   = "MMR-HERE-1"
)

func computerName() string {
	name, err := os.Hostname()
	if err != nil {
		return "Computer"
	}
	return name
}

// answerFinders tells a phone on the same network where this computer is. Only its name: pairing still takes the code.
func answerFinders(finder net.PacketConn, port int) {
	question := make([]byte, 64)
	for {
		length, sender, err := finder.ReadFrom(question)
		if err != nil {
			return
		}
		if string(question[:length]) == findQuestion {
			finder.WriteTo(fmt.Appendf(nil, "%s\n%d\n%s", findAnswer, port, computerName()), sender)
		}
	}
}

// ownAddresses lets the phone reach this computer when it can't find it, for example over a VPN.
func ownAddresses() []string {
	addresses := []string{}
	found, _ := net.InterfaceAddrs()
	for _, address := range found {
		network, isNetwork := address.(*net.IPNet)
		if isNetwork && network.IP.To4() != nil && !network.IP.IsLoopback() && !network.IP.IsLinkLocalUnicast() {
			addresses = append(addresses, network.IP.String())
		}
	}
	return addresses
}
