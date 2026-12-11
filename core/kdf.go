package core

// Password-based key derivation for the encrypted backup file (Kotlin Backup.kt).

import (
	"errors"
	"runtime/debug"

	"golang.org/x/crypto/argon2"
)

// Argon2idKey derives a 32-byte key with Argon2id (RFC 9106). memoryKiB is the memory
// cost in KiB, time the number of passes, threads the parallelism.
func Argon2idKey(password, salt []byte, time, memoryKiB, threads int) ([]byte, error) {
	if len(salt) < 16 {
		return nil, errors.New("salt too short")
	}
	if time < 1 || time > 16 || memoryKiB < 8*threads || memoryKiB > 1<<20 || threads < 1 || threads > 16 {
		return nil, errors.New("bad argon2id parameters")
	}
	k := argon2.IDKey(password, salt, uint32(time), uint32(memoryKiB), uint8(threads), 32)
	// Hand the work area (up to 1 GiB) back to the OS now instead of at the next GC cycle.
	debug.FreeOSMemory()
	return k, nil
}
