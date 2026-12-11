package core

// Integration tests: run against an in-process SSH server (PTY, env, shell,
// window-change, sftp subsystem, direct-tcpip) so the full client path is exercised
// without a network or a device. Tailscale itself is not exercised here (UseTailnet=false).

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/binary"
	"encoding/pem"
	"errors"
	"io"
	"net"
	"os"
	"path"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
	"unicode/utf8"

	"github.com/pkg/sftp"
	"golang.org/x/crypto/ssh"
)

type testServer struct {
	addr    string
	hostKey ssh.PublicKey
	winch   chan [2]int
	env     chan string
	dir     string
	// globalDelay holds replies to global requests (keepalives): 0 = reply at
	// once, >0 = reply after that many ns, <0 = never reply.
	globalDelay atomic.Int64
}

func startServer(t *testing.T, authorized ssh.PublicKey) *testServer {
	return startServerCfg(t, &ssh.ServerConfig{
		PublicKeyCallback: func(_ ssh.ConnMetadata, k ssh.PublicKey) (*ssh.Permissions, error) {
			if bytes.Equal(k.Marshal(), authorized.Marshal()) {
				return nil, nil
			}
			return nil, io.EOF
		},
	})
}

func startServerCfg(t *testing.T, cfg *ssh.ServerConfig) *testServer {
	t.Helper()
	_, hk, _ := ed25519.GenerateKey(rand.Reader)
	hostSigner, err := ssh.NewSignerFromKey(hk)
	if err != nil {
		t.Fatal(err)
	}
	cfg.AddHostKey(hostSigner)

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	ts := &testServer{
		addr:    ln.Addr().String(),
		hostKey: hostSigner.PublicKey(),
		winch:   make(chan [2]int, 4),
		env:     make(chan string, 8),
		dir:     t.TempDir(),
	}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go ts.serve(c, cfg)
		}
	}()
	return ts
}

func (ts *testServer) serve(c net.Conn, cfg *ssh.ServerConfig) {
	_, chans, reqs, err := ssh.NewServerConn(c, cfg)
	if err != nil {
		return
	}
	go func() {
		for r := range reqs {
			d := ts.globalDelay.Load()
			if d < 0 {
				continue // swallow: the client never gets a reply
			}
			time.Sleep(time.Duration(d))
			if r.WantReply {
				r.Reply(false, nil)
			}
		}
	}()
	for nc := range chans {
		switch nc.ChannelType() {
		case "session":
			ch, creqs, err := nc.Accept()
			if err != nil {
				continue
			}
			go ts.session(ch, creqs)
		case "direct-tcpip":
			var p struct {
				Host     string
				Port     uint32
				OrigHost string
				OrigPort uint32
			}
			if err := ssh.Unmarshal(nc.ExtraData(), &p); err != nil {
				nc.Reject(ssh.ConnectionFailed, "bad payload")
				continue
			}
			target, err := net.Dial("tcp", net.JoinHostPort(p.Host, fmtInt(int(p.Port))))
			if err != nil {
				nc.Reject(ssh.ConnectionFailed, err.Error())
				continue
			}
			ch, creqs, err := nc.Accept()
			if err != nil {
				target.Close()
				continue
			}
			go ssh.DiscardRequests(creqs)
			go func() { io.Copy(ch, target); ch.Close() }()
			go func() { io.Copy(target, ch); target.Close() }()
		default:
			nc.Reject(ssh.UnknownChannelType, "nope")
		}
	}
}

func (ts *testServer) session(ch ssh.Channel, reqs <-chan *ssh.Request) {
	for r := range reqs {
		switch r.Type {
		case "pty-req", "env":
			if r.Type == "env" {
				var kv struct{ K, V string }
				ssh.Unmarshal(r.Payload, &kv)
				ts.env <- kv.K + "=" + kv.V
			}
			r.Reply(true, nil)
		case "shell", "exec":
			r.Reply(true, nil)
			if r.Type == "exec" {
				var c struct{ Cmd string }
				ssh.Unmarshal(r.Payload, &c)
				if strings.HasPrefix(c.Cmd, "say ") { // one-shot command for Session.Exec
					ch.Write([]byte(strings.TrimPrefix(c.Cmd, "say ") + "\n"))
					ch.SendRequest("exit-status", false, ssh.Marshal(struct{ Status uint32 }{3}))
					ch.Close()
					return
				}
			}
			go func() {
				ch.Write([]byte("ready\r\n"))
				buf := make([]byte, 1024)
				for {
					n, err := ch.Read(buf)
					if n > 0 {
						ch.Write(append([]byte("echo:"), buf[:n]...))
					}
					if err != nil {
						return
					}
				}
			}()
		case "window-change":
			if len(r.Payload) >= 8 {
				cols := binary.BigEndian.Uint32(r.Payload[0:4])
				rows := binary.BigEndian.Uint32(r.Payload[4:8])
				ts.winch <- [2]int{int(cols), int(rows)}
			}
			if r.WantReply {
				r.Reply(true, nil)
			}
		case "subsystem":
			var s struct{ Name string }
			ssh.Unmarshal(r.Payload, &s)
			if s.Name != "sftp" {
				r.Reply(false, nil)
				continue
			}
			r.Reply(true, nil)
			srv, err := sftp.NewServer(ch, sftp.WithServerWorkingDirectory(ts.dir))
			if err != nil {
				ch.Close()
				return
			}
			go func() { srv.Serve(); ch.Close() }()
		default:
			if r.WantReply {
				r.Reply(false, nil)
			}
		}
	}
}

func fmtInt(i int) string {
	if i == 0 {
		return "0"
	}
	var b []byte
	for i > 0 {
		b = append([]byte{byte('0' + i%10)}, b...)
		i /= 10
	}
	return string(b)
}

// ---- helpers ----

type verifier struct {
	accept bool
	mu     sync.Mutex
	calls  []string
}

func (v *verifier) Verify(hostPort, keyType, fp, b64 string) bool {
	v.mu.Lock()
	defer v.mu.Unlock()
	v.calls = append(v.calls, keyType+" "+fp)
	return v.accept
}

type collector struct {
	mu     sync.Mutex
	buf    bytes.Buffer
	closed chan string
}

func newCollector() *collector { return &collector{closed: make(chan string, 1)} }
func (c *collector) OnData(b []byte) {
	c.mu.Lock()
	c.buf.Write(b)
	c.mu.Unlock()
}
func (c *collector) OnClosed(reason string) { c.closed <- reason }
func (c *collector) waitFor(t *testing.T, s string) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		c.mu.Lock()
		ok := strings.Contains(c.buf.String(), s)
		c.mu.Unlock()
		if ok {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	t.Fatalf("timeout waiting for %q; got %q", s, c.buf.String())
}

func splitHostPort(t *testing.T, addr string) (string, int) {
	h, p, err := net.SplitHostPort(addr)
	if err != nil {
		t.Fatal(err)
	}
	n := 0
	for _, r := range p {
		n = n*10 + int(r-'0')
	}
	return h, n
}

func connect(t *testing.T, ts *testServer, kp *KeyPair, v HostKeyVerifier, l SessionListener) (*Session, error) {
	h, p := splitHostPort(t, ts.addr)
	return Connect(nil, &ConnectOptions{
		Host: h, Port: p, User: "me", PrivateKey: kp.PrivatePEM,
		Cols: 90, Rows: 30, Env: "MOBILE_TERM=1",
	}, v, l)
}

func pub(t *testing.T, kp *KeyPair) ssh.PublicKey {
	k, _, _, _, err := ssh.ParseAuthorizedKey([]byte(kp.PublicKey))
	if err != nil {
		t.Fatal(err)
	}
	return k
}

// ---- tests ----

func TestKeysRoundTrip(t *testing.T) {
	kp, err := GenerateEd25519("phone")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(kp.PublicKey, "ssh-ed25519 ") || !strings.HasSuffix(kp.PublicKey, " phone") {
		t.Fatalf("public key line: %q", kp.PublicKey)
	}
	again, err := ImportKey(kp.PrivatePEM, "", "phone")
	if err != nil {
		t.Fatal(err)
	}
	if again.Fingerprint != kp.Fingerprint {
		t.Fatalf("fingerprint mismatch %s vs %s", again.Fingerprint, kp.Fingerprint)
	}

	// Encrypted key: passphrase required, then accepted.
	_, priv, _ := ed25519.GenerateKey(rand.Reader)
	blk, err := ssh.MarshalPrivateKeyWithPassphrase(priv, "enc", []byte("secret"))
	if err != nil {
		t.Fatal(err)
	}
	enc := pem.EncodeToMemory(blk)
	if _, err := ImportKey(enc, "", "x"); err == nil || err.Error() != "PASSPHRASE_REQUIRED" {
		t.Fatalf("want PASSPHRASE_REQUIRED, got %v", err)
	}
	if _, err := ImportKey(enc, "wrong", "x"); err == nil {
		t.Fatal("wrong passphrase accepted")
	}
	if _, err := ImportKey(enc, "secret", "x"); err != nil {
		t.Fatal(err)
	}
}

func TestSessionEndToEnd(t *testing.T) {
	kp, _ := GenerateEd25519("t")
	ts := startServer(t, pub(t, kp))
	v := &verifier{accept: true}
	c := newCollector()

	s, err := connect(t, ts, kp, v, c)
	if err != nil {
		t.Fatal(err)
	}
	if len(v.calls) != 1 || !strings.Contains(v.calls[0], "SHA256:") {
		t.Fatalf("verifier calls: %v", v.calls)
	}
	select {
	case e := <-ts.env:
		if e != "MOBILE_TERM=1" {
			t.Fatalf("env %q", e)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("env not sent")
	}

	c.waitFor(t, "ready")
	if err := s.Write([]byte("hello\r")); err != nil {
		t.Fatal(err)
	}
	c.waitFor(t, "echo:hello")

	if err := s.Resize(120, 40); err != nil {
		t.Fatal(err)
	}
	select {
	case w := <-ts.winch:
		if w != [2]int{120, 40} {
			t.Fatalf("winch %v", w)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("no window-change")
	}

	// SFTP upload (image for Claude)
	data := []byte("\x89PNG fake image")
	p, err := s.UploadFile("my shot.png", data)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(p, ".cache/panoterm/") || !strings.HasSuffix(p, "my_shot.png") {
		t.Fatalf("remote path %q", p)
	}
	matches, _ := filepath.Glob(filepath.Join(ts.dir, ".cache", "panoterm", "*my_shot.png"))
	if len(matches) != 1 {
		t.Fatalf("uploaded file not found under %s", ts.dir)
	}
	got, _ := os.ReadFile(matches[0])
	if !bytes.Equal(got, data) {
		t.Fatal("uploaded content differs")
	}
	if fi, err := os.Stat(matches[0]); err != nil || fi.Mode().Perm() != 0o600 {
		t.Fatalf("uploaded file mode: %v %v, want 0600", fi, err)
	}

	// Old uploads are pruned on the next upload; other files are left alone.
	upDir := filepath.Join(ts.dir, ".cache", "panoterm")
	old := filepath.Join(upDir, "1000-old.png")
	foreign := filepath.Join(upDir, "notes.txt")
	for _, f := range []string{old, foreign} {
		os.WriteFile(f, []byte("x"), 0o600)
		ago := time.Now().Add(-30 * 24 * time.Hour)
		os.Chtimes(f, ago, ago)
	}
	if _, err := s.UploadFile("second.png", data); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(old); !os.IsNotExist(err) {
		t.Fatal("old upload was not pruned")
	}
	if _, err := os.Stat(foreign); err != nil {
		t.Fatal("unrelated file was removed")
	}
	if _, err := os.Stat(matches[0]); err != nil {
		t.Fatal("fresh upload was removed")
	}

	// Streaming upload of a file bigger than the read-ahead, handed over in uneven pieces.
	big := make([]byte, 3<<20+12345)
	for i := range big {
		big[i] = byte(i * 7 % 251)
	}
	src := &fakeSource{data: big}
	bp, err := s.UploadStream("보고서 (최종).pdf", src)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasSuffix(bp, "-보고서__최종_.pdf") {
		t.Fatalf("remote path %q", bp)
	}
	if got, _ := os.ReadFile(filepath.Join(upDir, path.Base(bp))); !bytes.Equal(got, big) {
		t.Fatal("streamed upload differs")
	}

	// A source that fails midway leaves nothing behind.
	upBefore, _ := os.ReadDir(upDir)
	if _, err := s.UploadStream("broken.bin", &fakeSource{data: big, failAt: 1 << 20}); err == nil {
		t.Fatal("failing source: no error")
	}
	if after, _ := os.ReadDir(upDir); len(after) != len(upBefore) {
		t.Fatalf("partial upload left behind: %d files, was %d", len(after), len(upBefore))
	}

	// Download back to the phone.
	sink := &fakeSink{}
	n, err := s.Download(bp, sink)
	if err != nil {
		t.Fatal(err)
	}
	if n != int64(len(big)) || sink.size != int64(len(big)) || !bytes.Equal(sink.buf.Bytes(), big) {
		t.Fatalf("download: n=%d size=%d len=%d", n, sink.size, sink.buf.Len())
	}
	if _, err := s.Download("~/.cache", &fakeSink{}); err == nil {
		t.Fatal("download of a folder: no error")
	}
	if _, err := s.Download(bp, &fakeSink{failAt: 1 << 20}); err == nil {
		t.Fatal("failing sink: no error")
	}

	// Local port forward to a TCP echo server "on the remote side".
	echoLn, _ := net.Listen("tcp", "127.0.0.1:0")
	defer echoLn.Close()
	go func() {
		for {
			cc, err := echoLn.Accept()
			if err != nil {
				return
			}
			go func() { io.Copy(cc, cc); cc.Close() }()
		}
	}()
	_, echoPort := splitHostPort(t, echoLn.Addr().String())
	local, err := s.ForwardLocal("127.0.0.1", echoPort)
	if err != nil {
		t.Fatal(err)
	}
	fc, err := net.Dial("tcp", "127.0.0.1:"+fmtInt(local))
	if err != nil {
		t.Fatal(err)
	}
	fc.Write([]byte("ping"))
	buf := make([]byte, 4)
	fc.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, err := io.ReadFull(fc, buf); err != nil || string(buf) != "ping" {
		t.Fatalf("forward echo: %q %v", buf, err)
	}
	fc.Close()
	s.StopForward(local)
	if _, err := net.DialTimeout("tcp", "127.0.0.1:"+fmtInt(local), time.Second); err == nil {
		t.Fatal("forward still listening after StopForward")
	}
	if s.ForwardOpen(local) {
		t.Fatal("ForwardOpen after StopForward")
	}

	// Idle forwards close themselves, but never while a connection is open.
	oldIdle := forwardIdle
	forwardIdle = 300 * time.Millisecond
	idle, err := s.ForwardLocal("127.0.0.1", echoPort)
	forwardIdle = oldIdle
	if err != nil {
		t.Fatal(err)
	}
	hold, err := net.Dial("tcp", "127.0.0.1:"+fmtInt(idle))
	if err != nil {
		t.Fatal(err)
	}
	time.Sleep(700 * time.Millisecond)
	if !s.ForwardOpen(idle) {
		t.Fatal("forward closed while a connection was open")
	}
	hold.Close()
	deadline := time.Now().Add(3 * time.Second)
	for s.ForwardOpen(idle) && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
	}
	if s.ForwardOpen(idle) {
		t.Fatal("idle forward was not closed")
	}

	// Side-channel exec (autocomplete): output comes back, non-zero exit is not an error,
	// and nothing leaks into the interactive terminal.
	before := func() string { c.mu.Lock(); defer c.mu.Unlock(); return c.buf.String() }()
	got2, err := s.Exec("say service/ server-logs/", 3000)
	if err != nil || got2 != "service/ server-logs/\n" {
		t.Fatalf("exec: %q %v", got2, err)
	}
	time.Sleep(100 * time.Millisecond)
	if after := func() string { c.mu.Lock(); defer c.mu.Unlock(); return c.buf.String() }(); after != before {
		t.Fatal("exec output leaked into the terminal stream")
	}

	s.Close()
	select {
	case r := <-c.closed:
		if r == "" {
			t.Fatal("empty close reason")
		}
	case <-time.After(3 * time.Second):
		t.Fatal("OnClosed not called")
	}
}

func TestHostKeyRejected(t *testing.T) {
	kp, _ := GenerateEd25519("t")
	ts := startServer(t, pub(t, kp))
	_, err := connect(t, ts, kp, &verifier{accept: false}, newCollector())
	if err == nil || !strings.Contains(err.Error(), "host key rejected") {
		t.Fatalf("want host key rejected, got %v", err)
	}
}

func TestWrongKeyRejected(t *testing.T) {
	good, _ := GenerateEd25519("good")
	bad, _ := GenerateEd25519("bad")
	ts := startServer(t, pub(t, good))
	if _, err := connect(t, ts, bad, &verifier{accept: true}, newCollector()); err == nil {
		t.Fatal("unauthorized key was accepted")
	}
}

func connectPassword(t *testing.T, ts *testServer, pw string, l SessionListener) (*Session, error) {
	h, p := splitHostPort(t, ts.addr)
	return Connect(nil, &ConnectOptions{
		Host: h, Port: p, User: "me", Password: []byte(pw), Cols: 90, Rows: 30,
	}, &verifier{accept: true}, l)
}

func TestPasswordAuth(t *testing.T) {
	ts := startServerCfg(t, &ssh.ServerConfig{
		PasswordCallback: func(c ssh.ConnMetadata, pw []byte) (*ssh.Permissions, error) {
			if c.User() == "me" && string(pw) == "s3cret" {
				return nil, nil
			}
			return nil, io.EOF
		},
	})
	l := newCollector()
	s, err := connectPassword(t, ts, "s3cret", l)
	if err != nil {
		t.Fatal(err)
	}
	s.Close()
	if _, err := connectPassword(t, ts, "wrong", newCollector()); err == nil {
		t.Fatal("wrong password was accepted")
	}
}

// OpenSSH with PAM usually offers only keyboard-interactive for passwords.
func TestKeyboardInteractiveAuth(t *testing.T) {
	var asked atomic.Int32
	ts := startServerCfg(t, &ssh.ServerConfig{
		KeyboardInteractiveCallback: func(c ssh.ConnMetadata, ch ssh.KeyboardInteractiveChallenge) (*ssh.Permissions, error) {
			asked.Add(1)
			ans, err := ch("", "", []string{"Password: "}, []bool{false})
			if err != nil {
				return nil, err
			}
			if len(ans) == 1 && ans[0] == "s3cret" {
				return nil, nil
			}
			return nil, io.EOF
		},
	})
	s, err := connectPassword(t, ts, "s3cret", newCollector())
	if err != nil {
		t.Fatal(err)
	}
	s.Close()
	asked.Store(0)
	if _, err := connectPassword(t, ts, "wrong", newCollector()); err == nil {
		t.Fatal("wrong password was accepted")
	}
	if n := asked.Load(); n > 1 {
		t.Fatalf("wrong password sent %d times, want 1", n)
	}
}

// TermSession.kt skips auto-reconnect on these messages; keep them in sync.
func TestAuthFailureMessages(t *testing.T) {
	pwOnly := startServerCfg(t, &ssh.ServerConfig{
		PasswordCallback: func(ssh.ConnMetadata, []byte) (*ssh.Permissions, error) { return nil, io.EOF },
	})
	kiOnly := startServerCfg(t, &ssh.ServerConfig{
		KeyboardInteractiveCallback: func(_ ssh.ConnMetadata, ch ssh.KeyboardInteractiveChallenge) (*ssh.Permissions, error) {
			for {
				if _, err := ch("", "", []string{"Password: "}, []bool{false}); err != nil {
					return nil, err
				}
			}
		},
	})
	otp := startServerCfg(t, &ssh.ServerConfig{
		KeyboardInteractiveCallback: func(_ ssh.ConnMetadata, ch ssh.KeyboardInteractiveChallenge) (*ssh.Permissions, error) {
			_, err := ch("", "", []string{"Code: "}, []bool{true})
			return nil, err
		},
	})
	for _, c := range []struct {
		ts   *testServer
		want string
	}{{pwOnly, "unable to authenticate"}, {kiOnly, "password rejected"}, {otp, "server asked for more than a password"}} {
		_, err := connectPassword(t, c.ts, "x", newCollector())
		if err == nil || !strings.Contains(err.Error(), c.want) {
			t.Errorf("want %q, got %v", c.want, err)
		}
	}
}

func TestNoCredentials(t *testing.T) {
	if _, err := Connect(nil, &ConnectOptions{Host: "127.0.0.1", Port: 1}, &verifier{accept: true}, newCollector()); err == nil {
		t.Fatal("connect without key or password should fail")
	}
}

func shortKeepAlive(t *testing.T) {
	iv, mm := keepAliveInterval, keepAliveMaxMisses
	keepAliveInterval, keepAliveMaxMisses = 100*time.Millisecond, 3
	t.Cleanup(func() { keepAliveInterval, keepAliveMaxMisses = iv, mm })
}

// A single slow keepalive reply (longer than one interval, shorter than
// interval*maxMisses) must not drop the session.
func TestKeepAliveToleratesSlowReply(t *testing.T) {
	shortKeepAlive(t)
	kp, _ := GenerateEd25519("t")
	ts := startServer(t, pub(t, kp))
	ts.globalDelay.Store(int64(250 * time.Millisecond))
	c := newCollector()
	s, err := connect(t, ts, kp, &verifier{accept: true}, c)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	select {
	case r := <-c.closed:
		t.Fatalf("session dropped on slow keepalive: %s", r)
	case <-time.After(1500 * time.Millisecond):
	}
}

// No replies at all: the session closes after maxMisses intervals.
func TestKeepAliveTimeout(t *testing.T) {
	shortKeepAlive(t)
	kp, _ := GenerateEd25519("t")
	ts := startServer(t, pub(t, kp))
	ts.globalDelay.Store(-1)
	c := newCollector()
	start := time.Now()
	s, err := connect(t, ts, kp, &verifier{accept: true}, c)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	select {
	case r := <-c.closed:
		if r != "connection lost (keepalive timeout)" {
			t.Fatalf("reason %q", r)
		}
		// probe sent at 1 interval, then 3 unanswered intervals: ~400ms.
		if el := time.Since(start); el < 350*time.Millisecond {
			t.Fatalf("closed too early: %v", el)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("session not closed despite unanswered keepalives")
	}
}

// fakeHW mimics the Kotlin Keystore signer with a software ECDSA key.
type fakeHW struct{ k *ecdsa.PrivateKey }

func (f fakeHW) SignSHA256(data []byte) ([]byte, error) {
	h := sha256.Sum256(data)
	return ecdsa.SignASN1(rand.Reader, f.k, h[:])
}

func TestHardwareKeyConnect(t *testing.T) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	spki, _ := x509.MarshalPKIXPublicKey(&k.PublicKey)
	kp, err := HardwarePublicKey(spki, "strongbox")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(kp.PublicKey, "ecdsa-sha2-nistp256 ") {
		t.Fatalf("pub line %q", kp.PublicKey)
	}
	ts := startServer(t, pub(t, kp))
	h, p := splitHostPort(t, ts.addr)
	c := newCollector()
	s, err := ConnectHardware(nil, &ConnectOptions{Host: h, Port: p, User: "me", Cols: 80, Rows: 24}, spki, fakeHW{k}, &verifier{accept: true}, c)
	if err != nil {
		t.Fatal(err)
	}
	c.waitFor(t, "ready")
	s.Close()
}

func TestSetInterfaces(t *testing.T) {
	SetInterfaces("wlan0\t30\t1500\tum\t192.168.0.5/24,fe80::1/64\nlo\t1\t65536\tul\t127.0.0.1/8\n")
	ifs, _ := getInterfaces()
	if len(ifs) != 2 || ifs[0].Name != "wlan0" || len(ifs[0].AltAddrs) != 2 || !ifs[1].IsLoopback() {
		t.Fatalf("interfaces: %+v", ifs)
	}
	SetDNSServers("8.8.8.8, bogus ,1.1.1.1")
	envMu.Lock()
	defer envMu.Unlock()
	if len(dnsServers) != 2 {
		t.Fatalf("dns: %v", dnsServers)
	}
}

type fakeSource struct {
	data   []byte
	off    int
	calls  int
	failAt int
}

func (f *fakeSource) Read(max int) ([]byte, error) {
	if f.failAt > 0 && f.off >= f.failAt {
		return nil, errors.New("cancelled")
	}
	f.calls++
	n := max
	if f.calls%3 == 0 {
		n = max/3 + 1 // short reads happen with real streams too
	}
	if n > len(f.data)-f.off {
		n = len(f.data) - f.off
	}
	b := f.data[f.off : f.off+n]
	f.off += n
	return b, nil
}

type fakeSink struct {
	buf    bytes.Buffer
	size   int64
	failAt int
}

func (f *fakeSink) Start(size int64) error { f.size = size; return nil }

func (f *fakeSink) Write(p []byte) error {
	if f.failAt > 0 && f.buf.Len() >= f.failAt {
		return errors.New("cancelled")
	}
	f.buf.Write(p)
	return nil
}

func TestUploadName(t *testing.T) {
	for in, want := range map[string]string{
		"my shot.png":        "my_shot.png",
		`C:\dir\a b.txt`:     "a_b.txt",
		"x/../../etc/passwd": "passwd",
		"rm -rf $(x);`y`.sh": "rm_-rf___x___y_.sh",
		"한글 파일.hwp":          "한글_파일.hwp",
		"":                   "upload",
		"..":                 "upload",
		"/":                  "upload",
		"a\nb\x00.txt":       "a_b_.txt",
	} {
		if got := uploadName(in); got != want {
			t.Errorf("uploadName(%q) = %q, want %q", in, got, want)
		}
	}
	long := strings.Repeat("가", 100) + ".tar.gz"
	got := uploadName(long)
	if len(got) > uploadNameMax || !strings.HasSuffix(got, ".gz") || !utf8.ValidString(got) {
		t.Errorf("long name -> %q (%d bytes)", got, len(got))
	}
}

// After a network change the app probes the connection: a server that answers keeps the
// session, one that does not is dropped at once with its own reason.
func TestProbe(t *testing.T) {
	kp, _ := GenerateEd25519("t")
	ts := startServer(t, pub(t, kp))
	c := newCollector()
	s, err := connect(t, ts, kp, &verifier{accept: true}, c)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	if !s.Probe(2000) {
		t.Fatal("probe failed on a live connection")
	}
	ts.globalDelay.Store(-1)
	start := time.Now()
	if s.Probe(200) {
		t.Fatal("probe passed without a reply")
	}
	if el := time.Since(start); el > time.Second {
		t.Fatalf("probe took %v", el)
	}
	select {
	case r := <-c.closed:
		if r != "connection lost (network changed)" {
			t.Fatalf("reason %q", r)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("session not closed after a failed probe")
	}
	if s.Probe(200) {
		t.Fatal("probe on a closed session")
	}
}

func TestHostKeyAlgorithms(t *testing.T) {
	if hostKeyAlgorithms("") != nil {
		t.Fatal("no saved key: library default expected")
	}
	a := hostKeyAlgorithms(ssh.KeyAlgoED25519)
	if len(a) < 2 || a[0] != ssh.KeyAlgoED25519 {
		t.Fatalf("ed25519 not first: %v", a)
	}
	r := hostKeyAlgorithms(ssh.KeyAlgoRSA)
	if len(r) < 3 || keyTypeOfAlgo(r[0]) != ssh.KeyAlgoRSA || keyTypeOfAlgo(r[1]) != ssh.KeyAlgoRSA || keyTypeOfAlgo(r[2]) != ssh.KeyAlgoRSA {
		t.Fatalf("rsa algorithms not first: %v", r)
	}
	if len(a) != len(r) {
		t.Fatalf("lists differ in length: %d vs %d", len(a), len(r))
	}
}

// A server with an ECDSA and an Ed25519 host key shows the type the app already trusts.
func TestKnownKeyTypeFirst(t *testing.T) {
	kp, _ := GenerateEd25519("t")
	cfg := &ssh.ServerConfig{
		PublicKeyCallback: func(_ ssh.ConnMetadata, k ssh.PublicKey) (*ssh.Permissions, error) {
			if bytes.Equal(k.Marshal(), pub(t, kp).Marshal()) {
				return nil, nil
			}
			return nil, io.EOF
		},
	}
	ek, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	es, err := ssh.NewSignerFromKey(ek)
	if err != nil {
		t.Fatal(err)
	}
	cfg.AddHostKey(es)
	ts := startServerCfg(t, cfg) // adds the Ed25519 host key
	h, p := splitHostPort(t, ts.addr)
	for _, known := range []string{ssh.KeyAlgoED25519, ssh.KeyAlgoECDSA256} {
		v := &verifier{accept: true}
		s, err := Connect(nil, &ConnectOptions{Host: h, Port: p, User: "me", PrivateKey: kp.PrivatePEM, KnownKeyType: known}, v, newCollector())
		if err != nil {
			t.Fatal(err)
		}
		s.Close()
		if len(v.calls) != 1 || !strings.HasPrefix(v.calls[0], known+" ") {
			t.Fatalf("known %s: server showed %v", known, v.calls)
		}
	}
}

// Addresses resolved on the Android side are dialed; the host key stays saved under the name.
func TestDialAddrs(t *testing.T) {
	kp, _ := GenerateEd25519("t")
	ts := startServer(t, pub(t, kp))
	_, p := splitHostPort(t, ts.addr)
	var got string
	v := verifierFunc(func(hostPort string) bool { got = hostPort; return true })
	s, err := Connect(nil, &ConnectOptions{
		Host: "myserver.invalid", Port: p, User: "me", PrivateKey: kp.PrivatePEM,
		DialAddrs: "bogus, 127.0.0.2, 127.0.0.1",
	}, v, newCollector())
	if err != nil {
		t.Fatal(err)
	}
	s.Close()
	if got != net.JoinHostPort("myserver.invalid", fmtInt(p)) {
		t.Fatalf("host key checked for %q", got)
	}
}

type verifierFunc func(hostPort string) bool

func (f verifierFunc) Verify(hostPort, _, _, _ string) bool { return f(hostPort) }

func TestNoPublicDNSFallback(t *testing.T) {
	SetDNSServers("")
	SetPublicDNSFallback(false)
	t.Cleanup(func() { SetPublicDNSFallback(true) })
	if _, err := dialDNS(context.Background(), "udp", ""); err == nil {
		t.Fatal("dialed a public resolver with the fallback off")
	}
}
