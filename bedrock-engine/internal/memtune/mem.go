package memtune

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"runtime"
	"runtime/debug"
	"strconv"
	"strings"
	"time"
)

// MetricsSnapshot holds real process memory and activity metrics emitted to stdout for the Android host.
type MetricsSnapshot struct {
	Role      string  `json:"role"`
	RssMB     float64 `json:"rss_mb"`
	HeapMB    float64 `json:"heap_mb"`
	SysMB     float64 `json:"sys_mb"`
	Players   int     `json:"players"`
	MaxOnline int     `json:"max_players"`
	Target    string  `json:"target,omitempty"`
}

// ApplyFromEnv configures Go GC and soft memory limit optimized for low-RAM Android devices like the LG K40S.
func ApplyFromEnv(defaultLimitMB int) int {
	limitMB := defaultLimitMB
	if raw := strings.TrimSpace(os.Getenv("MINEHOST_MAX_RAM_MB")); raw != "" {
		if parsed, err := strconv.Atoi(raw); err == nil && parsed >= 24 {
			limitMB = parsed
		}
	}
	if os.Getenv("MINEHOST_IN_STANDBY") == "1" && limitMB < 128 {
		limitMB = 128
	}
	debug.SetMemoryLimit(int64(limitMB) * 1024 * 1024)
	debug.SetGCPercent(75)
	return limitMB
}

// StartMetricsReporter emits periodic [MINEHOST_METRICS] lines read by the Android ProcessSupervisor.
func StartMetricsReporter(ctx context.Context, role string, interval time.Duration, provider func() (players, maxPlayers int, target string)) {
	if os.Getenv("MINEHOST_IN_STANDBY") == "1" && role != "standby" {
		return
	}
	emitOnce := func() {
		var ms runtime.MemStats
		runtime.ReadMemStats(&ms)
		rssMB := readProcRssMB()
		if rssMB <= 0 {
			rssMB = float64(ms.Sys) / (1024.0 * 1024.0)
		}
		players, maxP, target := 0, 0, ""
		if provider != nil {
			players, maxP, target = provider()
		}
		snap := MetricsSnapshot{
			Role:      role,
			RssMB:     round1(rssMB),
			HeapMB:    round1(float64(ms.HeapAlloc) / (1024.0 * 1024.0)),
			SysMB:     round1(float64(ms.Sys) / (1024.0 * 1024.0)),
			Players:   players,
			MaxOnline: maxP,
			Target:    target,
		}
		if b, err := json.Marshal(snap); err == nil {
			fmt.Printf("[MINEHOST_METRICS] %s\n", string(b))
		}
	}

	ticker := time.NewTicker(interval)
	go func() {
		defer ticker.Stop()
		emitOnce()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				emitOnce()
			}
		}
	}()
}

func readProcRssMB() float64 {
	data, err := os.ReadFile("/proc/self/status")
	if err != nil {
		return 0
	}
	for _, line := range strings.Split(string(data), "\n") {
		if strings.HasPrefix(line, "VmRSS:") {
			fields := strings.Fields(line)
			if len(fields) >= 2 {
				if kb, err := strconv.ParseFloat(fields[1], 64); err == nil {
					return kb / 1024.0
				}
			}
		}
	}
	return 0
}

func round1(v float64) float64 {
	return float64(int(v*10+0.5)) / 10.0
}
