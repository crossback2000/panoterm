package core

// SSH sessions over the embedded tailnet (or a direct TCP connection).

import (
	"context"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/pkg/sftp"
	"golang.org/x/crypto/ssh"
)

// HostKeyVerifier is called during the handshake. It may block (e.g. while a
// dialog is shown) for up to ~2 minutes. Return true to accept the key.
type HostKeyVerifier interface {
	Verify(hostPort, keyType, fingerprint, keyBase64 string) bool
}

// SessionListener receives terminal output and the close event.
type SessionListener interface {
	OnData(data []byte)
	OnClosed(reason string)
}

// ConnectOptions is filled in from Kotlin.
type ConnectOptions struct {
	Host       string
	Port       int
	User       string
	PrivateKey []byte // OpenSSH/PEM private key, unencrypted
	Password   []byte // password authentication (used when PrivateKey is empty)
	UseTailnet bool
	Cols       int
	Rows       int
	Command    string // empty = login shell
	Env        string // "KEY=VALUE" lines, sent with SSH setenv (server AcceptEnv permitting)

	// KnownKeyType is the host key type saved for this host ("" = none yet). The server is
	// asked for that type first, so a server with several host keys keeps showing the one
	// the user already trusts instead of raising a false "host key changed" warning.
	KnownKeyType string

	// DialAddrs, when set, are the IP addresses to try in order for a direct (non-tailnet)
	// connection, resolved by Android so its DNS settings (Private DNS) apply. Host is still
	// what the host key is saved under. Comma separated.
	DialAddrs string

	// LegacyAlgorithms also offers SHA-1 key exchange, hmac-sha1 and ssh-rsa (SHA-1)
	// signatures, for servers too old for the default list (algos.go).
	LegacyAlgorithms bool
}

type Session struct {
	client    *ssh.Client
	sess      *ssh.Session
	stdin     io.WriteCloser
	l         SessionListener
	done      chan struct{}
	closeOnce sync.Once
	writeMu   sync.Mutex

	sftpMu     sync.Mutex
	sftpClient *sftp.Client // shared, opened on first use (files.go)
}

func Connect(n *Node, o *ConnectOptions, v HostKeyVerifier, l SessionListener) (*Session, error) {
	if o == nil {
		return nil, errors.New("nil options")
	}
	if len(o.PrivateKey) == 0 {
		if len(o.Password) == 0 {
			return nil, errors.New("no private key or password")
		}
		return openSession(n, o, passwordAuth(o.Password), v, l)
	}
	signer, err := ssh.ParsePrivateKey(o.PrivateKey)
	if err != nil {
		return nil, fmt.Errorf("private key: %w", err)
	}
	if signer, err = restrictSigner(signer, o.LegacyAlgorithms); err != nil {
		return nil, fmt.Errorf("private key: %w", err)
	}
	return openSession(n, o, []ssh.AuthMethod{ssh.PublicKeys(signer)}, v, l)
}

// passwordAuth offers the password both as "password" and as
// "keyboard-interactive": many servers (OpenSSH with PAM, e.g. Ubuntu's default)
// only accept passwords through keyboard-interactive.
func passwordAuth(pw []byte) []ssh.AuthMethod {
	p := string(pw)
	tries := 0
	return []ssh.AuthMethod{
		ssh.Password(p),
		ssh.KeyboardInteractive(func(_, _ string, questions []string, echos []bool) ([]string, error) {
			answers := make([]string, len(questions))
			for i := range questions {
				if echos[i] {
					// A visible prompt (e.g. an OTP or username) is not a password prompt.
					return nil, errors.New("server asked for more than a password")
				}
				answers[i] = p
			}
			if len(questions) > 0 {
				// Same password again would just fail again (and count toward lockouts).
				if tries++; tries > 1 {
					return nil, errors.New("password rejected")
				}
			}
			return answers, nil
		}),
	}
}

// ConnectHardware authenticates with a non-exportable key held by Android Keystore /
// StrongBox. publicKeySPKI is the X.509 SubjectPublicKeyInfo of the key; hs signs.
func ConnectHardware(n *Node, o *ConnectOptions, publicKeySPKI []byte, hs HardwareSigner, v HostKeyVerifier, l SessionListener) (*Session, error) {
	if o == nil {
		return nil, errors.New("nil options")
	}
	signer, err := newHardwareSigner(publicKeySPKI, hs)
	if err != nil {
		return nil, err
	}
	return openSession(n, o, []ssh.AuthMethod{ssh.PublicKeys(signer)}, v, l)
}

func openSession(n *Node, o *ConnectOptions, auth []ssh.AuthMethod, v HostKeyVerifier, l SessionListener) (*Session, error) {
	if l == nil {
		return nil, errors.New("nil listener")
	}
	var err error
	port := o.Port
	if port <= 0 {
		port = 22
	}
	addr := net.JoinHostPort(o.Host, strconv.Itoa(port))

	cfg := &ssh.ClientConfig{
		User:              o.User,
		Auth:              auth,
		HostKeyAlgorithms: hostKeyAlgorithms(o.KnownKeyType, o.LegacyAlgorithms),
		HostKeyCallback: func(_ string, _ net.Addr, key ssh.PublicKey) error {
			if v == nil {
				return errors.New("no host key verifier")
			}
			if !v.Verify(addr, key.Type(), ssh.FingerprintSHA256(key), base64.StdEncoding.EncodeToString(key.Marshal())) {
				return errors.New("host key rejected")
			}
			return nil
		},
	}
	applyAlgorithms(cfg, o.LegacyAlgorithms)

	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	var conn net.Conn
	if o.UseTailnet {
		if n == nil {
			return nil, errors.New("tailscale node is not available")
		}
		conn, err = n.dial(ctx, addr)
	} else {
		conn, err = dialDirect(ctx, addr, o.DialAddrs, strconv.Itoa(port))
	}
	if err != nil {
		return nil, fmt.Errorf("connect %s: %w", addr, err)
	}

	// Leave room for the user to read the host key dialog.
	conn.SetDeadline(time.Now().Add(150 * time.Second))
	c, chans, reqs, err := ssh.NewClientConn(conn, addr, cfg)
	if err != nil {
		conn.Close()
		return nil, err
	}
	conn.SetDeadline(time.Time{})
	client := ssh.NewClient(c, chans, reqs)

	sess, err := client.NewSession()
	if err != nil {
		client.Close()
		return nil, err
	}
	for _, kv := range strings.Split(o.Env, "\n") {
		if k, val, ok := strings.Cut(strings.TrimSpace(kv), "="); ok && k != "" {
			_ = sess.Setenv(k, val) // usually rejected unless AcceptEnv allows it
		}
	}
	cols, rows := o.Cols, o.Rows
	if cols <= 0 {
		cols = 80
	}
	if rows <= 0 {
		rows = 24
	}
	modes := ssh.TerminalModes{ssh.ECHO: 1, ssh.TTY_OP_ISPEED: 115200, ssh.TTY_OP_OSPEED: 115200}
	if err := sess.RequestPty("xterm-256color", rows, cols, modes); err != nil {
		client.Close()
		return nil, fmt.Errorf("pty: %w", err)
	}
	stdin, err := sess.StdinPipe()
	if err != nil {
		client.Close()
		return nil, err
	}
	stdout, err := sess.StdoutPipe()
	if err != nil {
		client.Close()
		return nil, err
	}
	if o.Command != "" {
		err = sess.Start(o.Command)
	} else {
		err = sess.Shell()
	}
	if err != nil {
		client.Close()
		return nil, fmt.Errorf("start: %w", err)
	}

	s := &Session{client: client, sess: sess, stdin: stdin, l: l, done: make(chan struct{})}
	go s.readLoop(stdout)
	go s.keepAlive(keepAliveInterval, keepAliveMaxMisses)
	go func() {
		err := sess.Wait()
		if err != nil {
			s.finish("session ended: " + err.Error())
		} else {
			s.finish("session ended")
		}
	}()
	return s, nil
}

// hostKeyAlgorithms lists the host key algorithms to offer, with those for the saved key type
// first. Strict: the secure list (strictHostKeyAlgos). Legacy: the library's full list,
// insecure ssh-rsa included; with nothing saved it is the library default (nil).
func hostKeyAlgorithms(known string, legacy bool) []string {
	var all []string
	if legacy {
		if known == "" {
			return nil
		}
		all = append(ssh.SupportedAlgorithms().HostKeys, ssh.InsecureAlgorithms().HostKeys...)
	} else {
		all = strictHostKeyAlgos()
	}
	var first, rest []string
	for _, a := range all {
		if known != "" && keyTypeOfAlgo(a) == known {
			first = append(first, a)
		} else {
			rest = append(rest, a)
		}
	}
	return append(first, rest...)
}

// keyTypeOfAlgo maps a host key algorithm to the key type it verifies (PublicKey.Type()).
func keyTypeOfAlgo(a string) string {
	switch a {
	case ssh.KeyAlgoRSASHA256, ssh.KeyAlgoRSASHA512:
		return ssh.KeyAlgoRSA
	case ssh.CertAlgoRSASHA256v01, ssh.CertAlgoRSASHA512v01:
		return ssh.CertAlgoRSAv01
	}
	return a
}

// dialDirect connects over TCP. With addrs (resolved on the Android side) it tries each in
// turn; without, Go resolves addr itself.
func dialDirect(ctx context.Context, addr, addrs, port string) (net.Conn, error) {
	var d net.Dialer
	var lastErr error
	for _, ip := range strings.Split(addrs, ",") {
		ip = strings.TrimSpace(ip)
		if net.ParseIP(ip) == nil {
			continue
		}
		c, err := d.DialContext(ctx, "tcp", net.JoinHostPort(ip, port))
		if err == nil {
			return c, nil
		}
		lastErr = err
		if ctx.Err() != nil {
			break
		}
	}
	if lastErr != nil {
		return nil, lastErr
	}
	return d.DialContext(ctx, "tcp", addr)
}

func (s *Session) readLoop(r io.Reader) {
	buf := make([]byte, 32*1024)
	for {
		k, err := r.Read(buf)
		if k > 0 {
			b := make([]byte, k)
			copy(b, buf[:k])
			s.l.OnData(b)
		}
		if err != nil {
			return
		}
	}
}

// Keepalive policy, like OpenSSH's ServerAliveInterval/ServerAliveCountMax:
// probe every keepAliveInterval and give up only after keepAliveMaxMisses
// consecutive intervals pass without a reply (~45-60s). Mobile links stall
// briefly all the time (Wi-Fi/LTE handover, Doze), so one slow reply must not
// kill the session. Vars so tests can shorten them.
var (
	keepAliveInterval  = 15 * time.Second
	keepAliveMaxMisses = 3
)

func (s *Session) keepAlive(interval time.Duration, maxMisses int) {
	t := time.NewTicker(interval)
	defer t.Stop()
	replies := make(chan error, 1) // at most one probe in flight
	pending := false
	misses := 0
	for {
		select {
		case <-s.done:
			return
		case err := <-replies:
			pending = false
			if err != nil {
				s.finish("connection lost: " + err.Error())
				return
			}
			misses = 0
		case <-t.C:
			if pending {
				misses++
				if misses >= maxMisses {
					s.finish("connection lost (keepalive timeout)")
					return
				}
				continue
			}
			pending = true
			go func() {
				_, _, err := s.client.SendRequest("keepalive@openssh.com", true, nil)
				replies <- err
			}()
		}
	}
}

// Probe checks that the connection still answers, after the phone switched networks: a
// keepalive that gets no reply within timeoutMs closes the session right away (the app then
// reconnects) instead of waiting ~45-60s for the regular keepalive to give up.
// Returns true when the server answered. Blocking.
func (s *Session) Probe(timeoutMs int) bool {
	select {
	case <-s.done:
		return false
	default:
	}
	reply := make(chan error, 1)
	go func() {
		_, _, err := s.client.SendRequest("keepalive@openssh.com", true, nil)
		reply <- err
	}()
	t := time.NewTimer(time.Duration(timeoutMs) * time.Millisecond)
	defer t.Stop()
	select {
	case err := <-reply:
		if err != nil {
			s.finish("connection lost: " + err.Error())
			return false
		}
		return true
	case <-t.C:
		s.finish("connection lost (network changed)")
		return false
	case <-s.done:
		return false
	}
}

func (s *Session) finish(reason string) {
	s.closeOnce.Do(func() {
		close(s.done)
		s.closeForwards()
		s.closeSFTP()
		s.sess.Close()
		s.client.Close()
		s.l.OnClosed(reason)
	})
}

// Write sends user input to the remote PTY.
func (s *Session) Write(b []byte) error {
	s.writeMu.Lock()
	defer s.writeMu.Unlock()
	_, err := s.stdin.Write(b)
	return err
}

// Resize changes the remote PTY size.
func (s *Session) Resize(cols, rows int) error {
	if cols <= 0 || rows <= 0 {
		return nil
	}
	return s.sess.WindowChange(rows, cols)
}

func (s *Session) Close() {
	s.finish("closed")
}
