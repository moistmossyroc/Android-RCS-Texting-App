package main

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"crypto/tls"
	"encoding/hex"
	"io"
	"log"
	"net"
	"net/http"
	"time"

	"github.com/coder/websocket"
)

const (
	outsidePort = 47822
	doorHeader  = "X-Door"
	// Tunnels end connections that are silent for about 100 seconds.
	stayAwakeEvery = 80 * time.Second
	answerLimit    = 30 * time.Second
)

// doorKey opens the way in from outside. It is made from what both sides know since pairing, and says nothing about the
// token itself: whoever runs the tunnel sees this key, but inside there is still our own encryption, and the token.
// Has to match `doorKey` on the phone.
func doorKey(tokenHash string) string {
	mac := hmac.New(sha256.New, []byte(tokenHash))
	mac.Write([]byte("door"))
	return hex.EncodeToString(mac.Sum(nil))
}

// tunnelListener hands the connections that came through the tunnel to a normal server.
type tunnelListener struct {
	connections chan net.Conn
	address     net.Addr
}

func (l tunnelListener) Accept() (net.Conn, error) { return <-l.connections, nil }
func (l tunnelListener) Close() error              { return nil }
func (l tunnelListener) Addr() net.Addr            { return l.address }

// receiveFromOutside waits for a tunnel on this computer, such as cloudflared, to bring the phone in. Only this computer
// itself can reach [address].
func (c *Computer) receiveFromOutside(address string) {
	for {
		log.Printf("waiting for the phone from outside: %v", c.listenOutside(address))
		time.Sleep(10 * time.Second)
	}
}

func (c *Computer) listenOutside(address string) error {
	security, err := c.config.read().tlsConfig()
	if err != nil {
		return err
	}
	listener, err := net.Listen("tcp", address)
	if err != nil {
		return err
	}
	return c.serveOutside(listener, security)
}

func (c *Computer) serveOutside(listener net.Listener, security *tls.Config) error {
	inside := tunnelListener{make(chan net.Conn), listener.Addr()}
	go newPhoneServer(c.pairedRoutes()).Serve(tls.NewListener(inside, security))
	routes := http.NewServeMux()
	routes.HandleFunc("GET /door", func(w http.ResponseWriter, r *http.Request) { c.openDoor(w, r, inside.connections) })
	return newPhoneServer(routes).Serve(listener)
}

func newPhoneServer(routes http.Handler) *http.Server {
	return &http.Server{Handler: routes, ReadHeaderTimeout: 15 * time.Second, IdleTimeout: 5 * time.Minute, ErrorLog: log.New(io.Discard, "", 0)}
}

func (c *Computer) openDoor(w http.ResponseWriter, r *http.Request, connections chan<- net.Conn) {
	phone := c.config.read().Phone
	if phone == nil || !hmac.Equal([]byte(r.Header.Get(doorHeader)), []byte(doorKey(phone.TokenHash))) {
		http.NotFound(w, r)
		return
	}
	socket, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	socket.SetReadLimit(-1)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	defer socket.CloseNow()
	outside := websocket.NetConn(ctx, socket, websocket.MessageBinary)
	// A web server stops waiting reads all the time, which would end a WebSocket for good. The pipe takes that in between.
	inside, ours := net.Pipe()
	go func() { io.Copy(ours, outside); ours.Close(); cancel() }()
	go func() { io.Copy(outside, ours); outside.Close(); cancel() }()
	connections <- inside
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(stayAwakeEvery):
		}
		asking, stop := context.WithTimeout(ctx, answerLimit)
		err := socket.Ping(asking)
		stop()
		if err != nil {
			return
		}
	}
}
