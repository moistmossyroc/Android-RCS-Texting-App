package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"errors"
	"math/big"
	"os"
	"path/filepath"
	"sync"
	"time"
)

// Phone is the one phone that may put its messages here.
type Phone struct {
	Name         string    `json:"name"`
	TokenHash    string    `json:"tokenHash"`
	LastBackupAt time.Time `json:"lastBackupAt"`
}

type settings struct {
	Folder      string      `json:"folder"`
	Phone       *Phone      `json:"phone,omitempty"`
	Certificate []byte      `json:"certificate"`
	PrivateKey  []byte      `json:"privateKey"`
	Alerts      string      `json:"alerts,omitempty"` // see alerts.go
	Check       Check       `json:"check"`
	Window      WindowPlace `json:"window"`
}

// Config is what this program remembers. It lives in the Windows user's own folder.
type Config struct {
	path  string
	mutex sync.Mutex
	now   settings
}

func loadConfig(dataDir string) (*Config, error) {
	config := &Config{path: filepath.Join(dataDir, "config.json")}
	content, err := os.ReadFile(config.path)
	if err == nil {
		return config, json.Unmarshal(content, &config.now)
	}
	if !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	certificate, privateKey, err := newIdentity()
	if err != nil {
		return nil, err
	}
	return config, config.change(func(s *settings) { s.Certificate, s.PrivateKey = certificate, privateKey })
}

func (c *Config) read() settings {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	copied := c.now
	if copied.Phone != nil {
		phone := *copied.Phone
		copied.Phone = &phone
	}
	return copied
}

func (c *Config) change(edit func(*settings)) error {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	edit(&c.now)
	content, err := json.MarshalIndent(c.now, "", "  ")
	if err != nil {
		return err
	}
	return replaceFile(c.path, content)
}

// replaceFile never leaves half a file behind.
func replaceFile(path string, content []byte) error {
	unfinished := path + ".part"
	if err := os.WriteFile(unfinished, content, 0o600); err != nil {
		return err
	}
	return os.Rename(unfinished, path)
}

// newIdentity makes the certificate the phone remembers this computer by. Nobody has to vouch for it.
func newIdentity() (certificate, privateKey []byte, err error) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, nil, err
	}
	template := &x509.Certificate{
		SerialNumber: big.NewInt(time.Now().UnixNano()),
		Subject:      pkix.Name{CommonName: "MMR Messages"},
		NotBefore:    time.Now().Add(-24 * time.Hour),
		NotAfter:     time.Now().AddDate(50, 0, 0),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	if certificate, err = x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key); err != nil {
		return nil, nil, err
	}
	privateKey, err = x509.MarshalECPrivateKey(key)
	return certificate, privateKey, err
}

func (s settings) tlsConfig() (*tls.Config, error) {
	key, err := x509.ParseECPrivateKey(s.PrivateKey)
	if err != nil {
		return nil, err
	}
	identity := tls.Certificate{Certificate: [][]byte{s.Certificate}, PrivateKey: key}
	return &tls.Config{Certificates: []tls.Certificate{identity}, MinVersion: tls.VersionTLS12}, nil
}

func (s settings) fingerprint() string { return hashOf(s.Certificate) }

func hashOf(content []byte) string {
	sum := sha256.Sum256(content)
	return hex.EncodeToString(sum[:])
}
