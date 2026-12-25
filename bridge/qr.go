package main

import (
	"crypto/rand"
	"fmt"
	"math/big"
	"net"
	"net/http"
	"sync"
	"time"

	"github.com/skip2/go-qrcode"
)

func renderQR(data string) ([]byte, error) {
	return qrcode.Encode(data, qrcode.Low, 768)
}

// qrPage shows the live QR code to a second screen on the same Wi-Fi, because
// the phone can't scan its own display. It only runs while pairing, listens
// only on the Wi-Fi address and needs a random code in the address.
type qrPage struct {
	lock sync.Mutex
	png  []byte
	srv  *http.Server
}

func (q *qrPage) set(png []byte) {
	q.lock.Lock()
	q.png = png
	q.lock.Unlock()
}

const qrHTML = `<!doctype html><meta name=viewport content="width=device-width"><title>Pair</title>
<body style="font-family:sans-serif;text-align:center;background:#fff"><h2>Scan with Google Messages</h2>
<p>Google Messages &rsaquo; profile picture &rsaquo; Device pairing &rsaquo; QR code scanner</p>
<img id=q width=420 height=420><p id=s></p><script>
function r(){var i=new Image();i.onload=function(){q.src=i.src;s.textContent=''};
i.onerror=function(){s.textContent='Pairing finished or stopped.'};i.src=location.pathname+'/qr.png?'+Date.now()}
r();setInterval(r,3000)</script>`

func (q *qrPage) start(ip string) (string, error) {
	q.stop()
	n, err := rand.Int(rand.Reader, big.NewInt(900000))
	if err != nil {
		return "", err
	}
	code := fmt.Sprintf("/%d", n.Int64()+100000)
	l, err := net.Listen("tcp", net.JoinHostPort(ip, "8765"))
	if err != nil {
		return "", err
	}
	mux := http.NewServeMux()
	mux.HandleFunc(code, func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = w.Write([]byte(qrHTML))
	})
	mux.HandleFunc(code+"/qr.png", func(w http.ResponseWriter, r *http.Request) {
		q.lock.Lock()
		png := q.png
		q.lock.Unlock()
		if png == nil {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "image/png")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = w.Write(png)
	})
	srv := &http.Server{Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	q.lock.Lock()
	q.srv = srv
	q.lock.Unlock()
	go func() { _ = srv.Serve(l) }()
	return "http://" + net.JoinHostPort(ip, "8765") + code, nil
}

func (q *qrPage) stop() {
	q.lock.Lock()
	srv := q.srv
	q.srv, q.png = nil, nil
	q.lock.Unlock()
	if srv != nil {
		_ = srv.Close()
	}
}
