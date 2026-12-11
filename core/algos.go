package core

// SSH algorithm policy. By default only 256-bit symmetric ciphers, SHA-2 MACs and
// SHA-2 signatures are offered, with the post-quantum hybrid key exchange first.
// ConnectOptions.LegacyAlgorithms switches a host back to the library's full default
// list (SHA-1 key exchange, hmac-sha1, ssh-rsa signatures) for old servers.

import (
	"slices"
	"strings"

	"golang.org/x/crypto/ssh"
)

var (
	strictKeyExchanges = []string{
		ssh.KeyExchangeMLKEM768X25519, // post-quantum hybrid (OpenSSH 9.9+)
		ssh.KeyExchangeCurve25519,
		ssh.KeyExchangeECDHP521,
		ssh.KeyExchangeECDHP384,
		ssh.KeyExchangeECDHP256,
		ssh.KeyExchangeDH16SHA512,
	}
	strictCiphers = []string{
		ssh.CipherAES256GCM,
		ssh.CipherChaCha20Poly1305,
		ssh.CipherAES256CTR,
	}
	strictMACs = []string{
		ssh.HMACSHA512ETM,
		ssh.HMACSHA256ETM,
		ssh.HMACSHA512,
		ssh.HMACSHA256,
	}
	// RSA user keys sign with SHA-2 only (no ssh-rsa / SHA-1 fallback).
	strictRSAAuth = []string{ssh.KeyAlgoRSASHA512, ssh.KeyAlgoRSASHA256}
)

// applyAlgorithms sets the negotiable algorithms on cfg. Legacy leaves the library defaults.
func applyAlgorithms(cfg *ssh.ClientConfig, legacy bool) {
	if legacy {
		return
	}
	cfg.KeyExchanges = slices.Clone(strictKeyExchanges)
	cfg.Ciphers = slices.Clone(strictCiphers)
	cfg.MACs = slices.Clone(strictMACs)
}

// strictHostKeyAlgos is the library's secure host key list (no ssh-rsa / SHA-1) with
// ssh-ed25519 first among the plain keys, so a new host shows its Ed25519 key when it has one.
func strictHostKeyAlgos() []string {
	all := ssh.SupportedAlgorithms().HostKeys
	out := make([]string, 0, len(all))
	for _, a := range all {
		if a != ssh.KeyAlgoED25519 {
			out = append(out, a)
		}
	}
	i := slices.IndexFunc(out, func(a string) bool { return !isCertAlgo(a) })
	if i < 0 {
		i = len(out)
	}
	return slices.Insert(out, i, ssh.KeyAlgoED25519)
}

func isCertAlgo(a string) bool {
	return strings.HasSuffix(a, "-cert-v01@openssh.com")
}

// restrictSigner keeps an RSA user key on rsa-sha2-512 / rsa-sha2-256 unless legacy is set.
func restrictSigner(s ssh.Signer, legacy bool) (ssh.Signer, error) {
	if legacy || s.PublicKey().Type() != ssh.KeyAlgoRSA {
		return s, nil
	}
	as, ok := s.(ssh.AlgorithmSigner)
	if !ok {
		return s, nil
	}
	return ssh.NewSignerWithAlgorithms(as, strictRSAAuth)
}
