package memtune

import (
	"context"
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
)

var (
	stdinWatchOnce sync.Once
	pidWatchOnce   sync.Once
)

// WatchParent triggers onParentDead if stdin reaches EOF or the parent PID disappears.
// Use WatchParentPID alone in processes that actively consume os.Stdin via bufio.Scanner.
func WatchParent(ctx context.Context, role string, onParentDead func()) {
	if os.Getenv("MINEHOST_WATCH_STDIN") == "1" {
		stdinWatchOnce.Do(func() {
			go func() {
				_, _ = io.Copy(io.Discard, os.Stdin)
				if ctx.Err() == nil {
					fmt.Printf("[MINEHOST_WATCHDOG] role=%s parent stdin closed; shutting down\n", role)
					if onParentDead != nil {
						onParentDead()
					}
				}
			}()
		})
	}
	WatchParentPID(ctx, role, onParentDead)
}

// WatchParentPID polls os.Getppid() when MINEHOST_PARENT_PID is set so orphaned native
// children exit cleanly if the Android host JVM is killed by the OS.
func WatchParentPID(ctx context.Context, role string, onParentDead func()) {
	rawParent := strings.TrimSpace(os.Getenv("MINEHOST_PARENT_PID"))
	if rawParent == "" {
		return
	}
	expectedParent, err := strconv.Atoi(rawParent)
	if err != nil || expectedParent <= 1 {
		return
	}
	pidWatchOnce.Do(func() {
		go func() {
			ticker := time.NewTicker(2 * time.Second)
			defer ticker.Stop()
			for {
				select {
				case <-ctx.Done():
					return
				case <-ticker.C:
					ppid := os.Getppid()
					if ppid != expectedParent || ppid <= 1 {
						if ctx.Err() == nil {
							fmt.Printf("[MINEHOST_WATCHDOG] role=%s parent pid %d gone (ppid=%d); shutting down\n", role, expectedParent, ppid)
							if onParentDead != nil {
								onParentDead()
							}
						}
						return
					}
				}
			}
		}()
	})
}
