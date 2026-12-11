package core

import (
	"bytes"
	"crypto/rand"
	"crypto/rsa"
	"encoding/hex"
	"encoding/pem"
	"io"
	"slices"
	"strings"
	"sync"
	"testing"

	"golang.org/x/crypto/ssh"
)

// algoServer accepts kp and records the algorithms each connection negotiated.
func algoServer(t *testing.T, authorized ssh.PublicKey, tweak func(*ssh.ServerConfig)) (*testServer, func() []ssh.NegotiatedAlgorithms) {
	var mu sync.Mutex
	var seen []ssh.NegotiatedAlgorithms
	cfg := &ssh.ServerConfig{
		PublicKeyCallback: func(m ssh.ConnMetadata, k ssh.PublicKey) (*ssh.Permissions, error) {
			if am, ok := m.(ssh.AlgorithmsConnMetadata); ok {
				mu.Lock()
				seen = append(seen, am.Algorithms())
				mu.Unlock()
			}
			if bytes.Equal(k.Marshal(), authorized.Marshal()) {
				return nil, nil
			}
			return nil, io.EOF
		},
	}
	if tweak != nil {
		tweak(cfg)
	}
	ts := startServerCfg(t, cfg)
	return ts, func() []ssh.NegotiatedAlgorithms {
		mu.Lock()
		defer mu.Unlock()
		return slices.Clone(seen)
	}
}

func connectAlgo(t *testing.T, ts *testServer, priv []byte, legacy bool) error {
	t.Helper()
	h, p := splitHostPort(t, ts.addr)
	s, err := Connect(nil, &ConnectOptions{Host: h, Port: p, User: "me", PrivateKey: priv, LegacyAlgorithms: legacy}, &verifier{accept: true}, newCollector())
	if err == nil {
		s.Close()
	}
	return err
}

// Against a modern server the strict list negotiates ML-KEM, AES-256-GCM and Ed25519.
func TestStrictAlgorithmsNegotiated(t *testing.T) {
	kp, _ := GenerateEd25519("t")
	ts, seen := algoServer(t, pub(t, kp), nil)
	if err := connectAlgo(t, ts, kp.PrivatePEM, false); err != nil {
		t.Fatal(err)
	}
	a := seen()
	if len(a) == 0 {
		t.Fatal("no algorithms recorded")
	}
	got := a[0]
	if got.KeyExchange != ssh.KeyExchangeMLKEM768X25519 {
		t.Errorf("kex %s", got.KeyExchange)
	}
	if got.Read.Cipher != ssh.CipherAES256GCM || got.Write.Cipher != ssh.CipherAES256GCM {
		t.Errorf("ciphers %s / %s", got.Read.Cipher, got.Write.Cipher)
	}
	if got.HostKey != ssh.KeyAlgoED25519 {
		t.Errorf("host key %s", got.HostKey)
	}
}

// Every algorithm in the strict lists is one the library supports and does not call insecure.
func TestStrictListsAreSecure(t *testing.T) {
	sup, bad := ssh.SupportedAlgorithms(), ssh.InsecureAlgorithms()
	check := func(kind string, list, supported, insecure []string) {
		for _, a := range list {
			if !slices.Contains(supported, a) || slices.Contains(insecure, a) {
				t.Errorf("%s %s: not a supported secure algorithm", kind, a)
			}
			if strings.Contains(a, "sha1") || strings.Contains(a, "128") {
				t.Errorf("%s %s: SHA-1 or 128-bit", kind, a)
			}
		}
	}
	check("kex", strictKeyExchanges, sup.KeyExchanges, bad.KeyExchanges)
	check("cipher", strictCiphers, sup.Ciphers, bad.Ciphers)
	check("mac", strictMACs, sup.MACs, bad.MACs)
	check("hostkey", strictHostKeyAlgos(), sup.HostKeys, bad.HostKeys)
	if slices.Contains(strictHostKeyAlgos(), ssh.KeyAlgoRSA) {
		t.Error("ssh-rsa (SHA-1) host key offered")
	}
}

// A server limited to old algorithms is refused by default (with the message TermSession
// looks for) and reached with LegacyAlgorithms.
func TestLegacyAlgorithmsOptIn(t *testing.T) {
	kp, _ := GenerateEd25519("t")
	cases := map[string]func(*ssh.ServerConfig){
		"kex dh14-sha1": func(c *ssh.ServerConfig) { c.KeyExchanges = []string{ssh.InsecureKeyExchangeDH14SHA1} },
		"cipher aes128": func(c *ssh.ServerConfig) { c.Ciphers = []string{ssh.CipherAES128CTR} },
		"mac hmac-sha1": func(c *ssh.ServerConfig) {
			c.Ciphers = []string{ssh.CipherAES256CTR}
			c.MACs = []string{ssh.HMACSHA1}
		},
	}
	for name, tweak := range cases {
		t.Run(name, func(t *testing.T) {
			ts, _ := algoServer(t, pub(t, kp), tweak)
			err := connectAlgo(t, ts, kp.PrivatePEM, false)
			if err == nil || !strings.Contains(err.Error(), "no common algorithm") {
				t.Fatalf("strict: want no common algorithm, got %v", err)
			}
			if err := connectAlgo(t, ts, kp.PrivatePEM, true); err != nil {
				t.Fatalf("legacy: %v", err)
			}
		})
	}
}

// An RSA user key signs with SHA-2 only, unless LegacyAlgorithms is set.
func TestRSAUserKeySHA2Only(t *testing.T) {
	rk, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	blk, err := ssh.MarshalPrivateKey(rk, "rsa")
	if err != nil {
		t.Fatal(err)
	}
	priv := pem.EncodeToMemory(blk)
	signer, _ := ssh.NewSignerFromKey(rk)

	ts, _ := algoServer(t, signer.PublicKey(), nil)
	if err := connectAlgo(t, ts, priv, false); err != nil {
		t.Fatalf("rsa-sha2 server: %v", err)
	}
	old, _ := algoServer(t, signer.PublicKey(), func(c *ssh.ServerConfig) { c.PublicKeyAuthAlgorithms = []string{ssh.KeyAlgoRSA} })
	if err := connectAlgo(t, old, priv, false); err == nil {
		t.Fatal("strict: logged in with an ssh-rsa (SHA-1) signature")
	}
	if err := connectAlgo(t, old, priv, true); err != nil {
		t.Fatalf("legacy: %v", err)
	}
}

func TestHostKeyAlgorithms(t *testing.T) {
	if hostKeyAlgorithms("", true) != nil {
		t.Fatal("legacy, no saved key: library default expected")
	}
	if s := hostKeyAlgorithms("", false); !slices.Equal(s, strictHostKeyAlgos()) {
		t.Fatalf("strict, no saved key: %v", s)
	}
	for _, legacy := range []bool{false, true} {
		a := hostKeyAlgorithms(ssh.KeyAlgoED25519, legacy)
		if len(a) < 2 || a[0] != ssh.KeyAlgoED25519 {
			t.Fatalf("legacy=%v: ed25519 not first: %v", legacy, a)
		}
		r := hostKeyAlgorithms(ssh.KeyAlgoRSA, legacy)
		n := 2 // rsa-sha2-256, rsa-sha2-512
		if legacy {
			n = 3 // + ssh-rsa
		}
		for i := 0; i < n; i++ {
			if len(r) <= i || keyTypeOfAlgo(r[i]) != ssh.KeyAlgoRSA {
				t.Fatalf("legacy=%v: rsa algorithms not first: %v", legacy, r)
			}
		}
		if len(a) != len(r) {
			t.Fatalf("legacy=%v: lists differ in length: %d vs %d", legacy, len(a), len(r))
		}
		if !legacy && slices.Contains(r, ssh.KeyAlgoRSA) {
			t.Fatalf("strict list offers ssh-rsa: %v", r)
		}
	}
}

// Pinned output, also checked by the app's BackupCryptoTest against BouncyCastle: both
// implementations must derive the same backup key.
func TestArgon2idKey(t *testing.T) {
	salt := make([]byte, 16)
	for i := range salt {
		salt[i] = byte(i)
	}
	k, err := Argon2idKey([]byte("correct horse 한글"), salt, 3, 256*1024, 4)
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("argon2id(t=3,m=256MiB,p=4) = %s", hex.EncodeToString(k))
	small, err := Argon2idKey([]byte("correct horse 한글"), salt, 2, 64, 1)
	if err != nil {
		t.Fatal(err)
	}
	if got, want := hex.EncodeToString(small), argon2idSmallVector; got != want {
		t.Fatalf("argon2id small vector %s, want %s", got, want)
	}
	for _, bad := range [][3]int{{0, 1024, 1}, {3, 4, 1}, {3, 2 << 20, 4}, {3, 1024, 0}, {3, 1024, 17}} {
		if _, err := Argon2idKey([]byte("x"), salt, bad[0], bad[1], bad[2]); err == nil {
			t.Errorf("params %v accepted", bad)
		}
	}
	if _, err := Argon2idKey([]byte("x"), salt[:8], 3, 1024, 1); err == nil {
		t.Error("short salt accepted")
	}
}

const argon2idSmallVector = "a403ff0802f256e1d1d1422cc7d4484c65c1282afb5d3bf661f20675565a237f"
