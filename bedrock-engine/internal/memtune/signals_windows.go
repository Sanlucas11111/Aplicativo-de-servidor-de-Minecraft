//go:build windows

package memtune

// ConfigurePosixSignals is a no-op on Windows.
func ConfigurePosixSignals() {}
