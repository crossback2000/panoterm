package core

// File transfers between the phone and the server over SFTP:
//   - upload a picture or any file to ~/.cache/panoterm/ and type its path into the prompt;
//   - save a server file to the phone (file browser).
//
// Kotlin hands over an InputStream / OutputStream wrapped as ByteSource / ByteSink, so a
// file never has to fit in memory, and several SFTP requests are kept in flight so the
// round trip over the tailnet doesn't set the speed.

import (
	"bufio"
	"bytes"
	"errors"
	"fmt"
	"io"
	"os"
	"path"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

// ByteSource is implemented in Kotlin over an InputStream.
type ByteSource interface {
	// Read returns up to max bytes. An empty result means the end of the data;
	// throwing aborts the transfer.
	Read(max int) ([]byte, error)
}

// ByteSink is implemented in Kotlin over an OutputStream.
type ByteSink interface {
	// Start is called once, before any data, with the file's size.
	Start(size int64) error
	// Write takes the next piece of the file; throwing aborts the transfer.
	Write(p []byte) error
}

// transferChunk is how much crosses JNI per call (SFTP itself moves 32 KB packets).
const transferChunk = 256 << 10

// transferConcurrency is the number of SFTP write requests in flight during an upload.
const transferConcurrency = 64

type sourceReader struct {
	src ByteSource
	err error
}

func (r *sourceReader) Read(p []byte) (int, error) {
	if r.err != nil {
		return 0, r.err
	}
	n := len(p)
	if n > transferChunk {
		n = transferChunk
	}
	b, err := r.src.Read(n)
	switch {
	case err != nil:
		r.err = err
		return 0, err
	case len(b) == 0:
		r.err = io.EOF
		return 0, io.EOF
	case len(b) > len(p):
		r.err = errors.New("source returned more than asked")
		return 0, r.err
	}
	return copy(p, b), nil
}

type sinkWriter struct{ dst ByteSink }

func (w sinkWriter) Write(p []byte) (int, error) {
	if err := w.dst.Write(p); err != nil {
		return 0, err
	}
	return len(p), nil
}

// UploadFile stores data under ~/.cache/panoterm/ on the server and returns the
// absolute remote path (suitable for pasting into a Claude Code prompt).
func (s *Session) UploadFile(name string, data []byte) (string, error) {
	return s.upload(name, bytes.NewReader(data))
}

// UploadStream is UploadFile for data of any size, read from src as it is sent.
// If src fails or the connection drops, the partial file is removed.
func (s *Session) UploadStream(name string, src ByteSource) (string, error) {
	// SFTP asks for 32 KB at a time; read bigger pieces from Kotlin.
	return s.upload(name, bufio.NewReaderSize(&sourceReader{src: src}, transferChunk))
}

func (s *Session) upload(name string, r io.Reader) (string, error) {
	c, err := s.sftpc()
	if err != nil {
		return "", err
	}

	dir := uploadDir
	if err := c.MkdirAll(dir); err != nil {
		s.sftpFailed(c, err)
		return "", fmt.Errorf("mkdir %s: %w", dir, err)
	}
	// Screenshots and documents can be sensitive: keep them readable by the user only.
	_ = c.Chmod(dir, 0o700)
	p := path.Join(dir, fmt.Sprintf("%d-%s", time.Now().Unix(), uploadName(name)))
	f, err := c.OpenFile(p, os.O_WRONLY|os.O_CREATE|os.O_TRUNC)
	if err != nil {
		s.sftpFailed(c, err)
		return "", err
	}
	_ = c.Chmod(p, 0o600) // before any data is written
	_, err = f.ReadFromWithConcurrency(r, transferConcurrency)
	if cerr := f.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		_ = c.Remove(p)
		s.sftpFailed(c, err)
		return "", err
	}
	pruneUploads(c, dir, time.Now().Add(-uploadMaxAge))
	if abs, err := c.RealPath(p); err == nil {
		return abs, nil
	}
	return p, nil
}

// uploadNameMax caps the file name (bytes) after the "<unix>-" prefix.
const uploadNameMax = 120

// uploadName keeps letters (any script), digits and ._-+@,= of the phone's file name and
// turns everything else into '_', so the path can be typed at a shell prompt or into
// Claude Code without quoting.
func uploadName(name string) string {
	base := path.Base(strings.ReplaceAll(name, "\\", "/"))
	base = strings.Map(func(r rune) rune {
		if unicode.IsLetter(r) || unicode.IsDigit(r) || strings.ContainsRune("._-+@,=", r) {
			return r
		}
		return '_'
	}, base)
	if strings.Trim(base, "._") == "" {
		return "upload"
	}
	if len(base) > uploadNameMax {
		ext := path.Ext(base)
		if len(ext) > 16 {
			ext = ""
		}
		stem := base[:uploadNameMax-len(ext)]
		for !utf8.ValidString(stem) { // don't cut a character in half
			stem = stem[:len(stem)-1]
		}
		base = stem + ext
	}
	return base
}

// Download sends the server file p to dst (Start with its size, then the data) and
// returns the number of bytes sent.
func (s *Session) Download(p string, dst ByteSink) (int64, error) {
	c, err := s.sftpc()
	if err != nil {
		return 0, err
	}
	abs, err := resolve(c, p)
	if err != nil {
		s.sftpFailed(c, err)
		return 0, err
	}
	if real, err := c.RealPath(abs); err == nil {
		abs = real
	}
	st, err := c.Stat(abs)
	if err != nil {
		s.sftpFailed(c, err)
		return 0, err
	}
	if st.IsDir() {
		return 0, errors.New("폴더입니다")
	}
	if !st.Mode().IsRegular() {
		return 0, errors.New("일반 파일이 아닙니다")
	}
	f, err := c.Open(abs)
	if err != nil {
		s.sftpFailed(c, err)
		return 0, err
	}
	defer f.Close()
	if err := dst.Start(st.Size()); err != nil {
		return 0, err
	}
	w := bufio.NewWriterSize(sinkWriter{dst}, transferChunk)
	n, err := f.WriteTo(w) // reads ahead with several requests in flight
	if err == nil {
		err = w.Flush()
	}
	if err != nil {
		s.sftpFailed(c, err)
		return n, err
	}
	return n, nil
}
