package main

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"strings"
	"sync"
	"time"
)

const (
	codeLetters  = "0123456789ABCDEFGHJKMNPQRSTVWXYZ" // no I, L, O or U, which look like others
	codeLength   = 12
	codeLifetime = 10 * time.Minute
	codeTries    = 5
)

// proofOf shows that [side] knows the code, and which certificate it sees. Someone in between has another certificate,
// and 60 random bits are too many to guess the code from the proof.
func proofOf(code, side, fingerprint string) string {
	mac := hmac.New(sha256.New, []byte(code))
	mac.Write([]byte(side + ":" + fingerprint))
	return hex.EncodeToString(mac.Sum(nil))
}

func newCode() string {
	random := make([]byte, codeLength)
	rand.Read(random)
	var code strings.Builder
	for _, value := range random {
		code.WriteByte(codeLetters[int(value)%len(codeLetters)])
	}
	return code.String()
}

func newToken() string {
	random := make([]byte, 32)
	rand.Read(random)
	return hex.EncodeToString(random)
}

// Pairing holds the code that is on the screen, if any.
type Pairing struct {
	mutex     sync.Mutex
	code      string
	expiresAt time.Time
	triesLeft int
}

func (p *Pairing) start(now time.Time) string {
	p.mutex.Lock()
	defer p.mutex.Unlock()
	p.code, p.expiresAt, p.triesLeft = newCode(), now.Add(codeLifetime), codeTries
	return p.code
}

func (p *Pairing) stop() {
	p.mutex.Lock()
	defer p.mutex.Unlock()
	p.code = ""
}

// open is the code that is still good, or "".
func (p *Pairing) open(now time.Time) string {
	p.mutex.Lock()
	defer p.mutex.Unlock()
	if now.After(p.expiresAt) {
		p.code = ""
	}
	return p.code
}

// accept answers with this computer's own proof. A code works once.
func (p *Pairing) accept(proof, fingerprint string, now time.Time) (answer string, isRight bool) {
	p.mutex.Lock()
	defer p.mutex.Unlock()
	if p.code == "" || now.After(p.expiresAt) {
		return "", false
	}
	if !hmac.Equal([]byte(proof), []byte(proofOf(p.code, "phone", fingerprint))) {
		if p.triesLeft--; p.triesLeft <= 0 {
			p.code = ""
		}
		return "", false
	}
	answer = proofOf(p.code, "computer", fingerprint)
	p.code = ""
	return answer, true
}
