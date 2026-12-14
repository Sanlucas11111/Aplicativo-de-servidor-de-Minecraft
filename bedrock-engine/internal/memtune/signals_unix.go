//go:build !windows

package memtune

import (
	"os/signal"
	"syscall"
)

// ConfigurePosixSignals shields long-lived native server processes from SIGHUP/SIGPIPE
// disconnects on Android PTY and socket transitions (matching Termux process hardening).
func ConfigurePosixSignals() {
	signal.Ignore(syscall.SIGHUP, syscall.SIGPIPE)
}
