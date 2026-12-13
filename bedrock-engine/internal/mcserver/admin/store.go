package admin

import (
	"encoding/json"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"

	"github.com/sandertv/gophertunnel/minecraft/protocol/login"
)

type BanEntry struct {
	Name   string `json:"name"`
	Reason string `json:"reason"`
}

// Store persists ops, whitelist, and bans JSON files and implements Dragonfly's server.Allower.
type Store struct {
	mu               sync.RWMutex
	dir              string
	whitelistEnabled bool
	ops              map[string]bool
	whitelist        map[string]bool
	bans             map[string]BanEntry
}

func NewStore(configDir string, whitelistEnabled bool) *Store {
	s := &Store{
		dir:              configDir,
		whitelistEnabled: whitelistEnabled,
		ops:              make(map[string]bool),
		whitelist:        make(map[string]bool),
		bans:             make(map[string]BanEntry),
	}
	s.Load()
	return s
}

func (s *Store) Load() {
	s.mu.Lock()
	defer s.mu.Unlock()
	_ = os.MkdirAll(s.dir, 0755)

	var opNames []string
	if b, err := os.ReadFile(filepath.Join(s.dir, "ops.json")); err == nil && json.Unmarshal(b, &opNames) == nil {
		for _, n := range opNames {
			if k := norm(n); k != "" {
				s.ops[k] = true
			}
		}
	}
	var wlNames []string
	if b, err := os.ReadFile(filepath.Join(s.dir, "whitelist.json")); err == nil && json.Unmarshal(b, &wlNames) == nil {
		for _, n := range wlNames {
			if k := norm(n); k != "" {
				s.whitelist[k] = true
			}
		}
	}
	var banList []BanEntry
	if b, err := os.ReadFile(filepath.Join(s.dir, "bans.json")); err == nil && json.Unmarshal(b, &banList) == nil {
		for _, entry := range banList {
			if k := norm(entry.Name); k != "" {
				s.bans[k] = entry
			}
		}
	}
}

func (s *Store) saveLocked() {
	_ = os.MkdirAll(s.dir, 0755)
	ops := make([]string, 0, len(s.ops))
	for k := range s.ops {
		ops = append(ops, k)
	}
	wl := make([]string, 0, len(s.whitelist))
	for k := range s.whitelist {
		wl = append(wl, k)
	}
	bans := make([]BanEntry, 0, len(s.bans))
	for _, b := range s.bans {
		bans = append(bans, b)
	}
	if b, err := json.MarshalIndent(ops, "", "  "); err == nil {
		_ = os.WriteFile(filepath.Join(s.dir, "ops.json"), b, 0644)
	}
	if b, err := json.MarshalIndent(wl, "", "  "); err == nil {
		_ = os.WriteFile(filepath.Join(s.dir, "whitelist.json"), b, 0644)
	}
	if b, err := json.MarshalIndent(bans, "", "  "); err == nil {
		_ = os.WriteFile(filepath.Join(s.dir, "bans.json"), b, 0644)
	}
}

// Allow implements server.Allower.
func (s *Store) Allow(_ net.Addr, d login.IdentityData, _ login.ClientData) (string, bool) {
	k := norm(d.DisplayName)
	s.mu.RLock()
	defer s.mu.RUnlock()
	if b, banned := s.bans[k]; banned {
		reason := b.Reason
		if reason == "" {
			reason = "Você foi banido deste servidor."
		}
		return reason, false
	}
	if s.whitelistEnabled && !s.whitelist[k] && !s.ops[k] {
		return "Você não está na whitelist deste servidor.", false
	}
	return "", true
}

func (s *Store) IsOp(name string) bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.ops[norm(name)]
}

func (s *Store) SetOp(name string, op bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := norm(name)
	if k == "" {
		return
	}
	if op {
		s.ops[k] = true
	} else {
		delete(s.ops, k)
	}
	s.saveLocked()
}

func (s *Store) SetWhitelistEnabled(enabled bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.whitelistEnabled = enabled
}

func (s *Store) WhitelistEnabled() bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.whitelistEnabled
}

func (s *Store) AddWhitelist(name string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if k := norm(name); k != "" {
		s.whitelist[k] = true
		s.saveLocked()
	}
}

func (s *Store) RemoveWhitelist(name string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.whitelist, norm(name))
	s.saveLocked()
}

func (s *Store) Ban(name, reason string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if k := norm(name); k != "" {
		s.bans[k] = BanEntry{Name: name, Reason: reason}
		s.saveLocked()
	}
}

func (s *Store) Pardon(name string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := norm(name)
	_, ok := s.bans[k]
	if ok {
		delete(s.bans, k)
		s.saveLocked()
	}
	return ok
}

func (s *Store) Snapshot() (ops []string, whitelist []string, bans []BanEntry, wlOn bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	for k := range s.ops {
		ops = append(ops, k)
	}
	for k := range s.whitelist {
		whitelist = append(whitelist, k)
	}
	for _, b := range s.bans {
		bans = append(bans, b)
	}
	return ops, whitelist, bans, s.whitelistEnabled
}

func norm(name string) string {
	return strings.ToLower(strings.TrimSpace(name))
}
