package pcpanel

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestPCPanelStatusAndWorldAPIs(t *testing.T) {
	tmp := t.TempDir()
	mgr, err := newManager(tmp)
	if err != nil {
		t.Fatalf("newManager failed: %v", err)
	}
	defer mgr.StopAll()

	h := mgr.routes()

	// 1. Verify GET /api/status returns settings + 16 Bedrock versions + logs
	req := httptest.NewRequest(http.MethodGet, "/api/status", nil)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on /api/status, got %d", rec.Code)
	}
	var st struct {
		OS       string      `json:"os"`
		Arch     string      `json:"arch"`
		Settings Settings    `json:"settings"`
		Versions []any       `json:"versions"`
		Tunnel   TunnelState `json:"tunnel"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &st); err != nil {
		t.Fatalf("decode /api/status: %v", err)
	}
	if st.OS == "" || st.Arch == "" {
		t.Fatalf("expected os and arch in /api/status, got os=%q arch=%q", st.OS, st.Arch)
	}
	if st.Settings.ExternalPort != 19132 || !st.Settings.FixedPortLocked || !st.Settings.EnableTCP || st.Settings.SchemaVersion != 3 || st.Settings.ImportedChunkMode != "auto" || len(st.Versions) < 15 {
		t.Fatalf("unexpected status payload: port=%d locked=%v tcp=%v schema=%d imported=%q versions=%d",
			st.Settings.ExternalPort, st.Settings.FixedPortLocked, st.Settings.EnableTCP, st.Settings.SchemaVersion, st.Settings.ImportedChunkMode, len(st.Versions))
	}
	if st.Tunnel.Status != "OFFLINE" {
		t.Fatalf("unexpected initial tunnel status: %+v", st.Tunnel)
	}

	// Regression check: legacy pc_settings.json without schema_version and enable_tcp=false must migrate to EnableTCP=true
	legacyDir := t.TempDir()
	_ = os.MkdirAll(filepath.Join(legacyDir, "server"), 0755)
	_ = os.WriteFile(filepath.Join(legacyDir, "server", "pc_settings.json"), []byte(`{"external_port":19132,"enable_tcp":false}`), 0644)
	mgrLegacy, err := newManager(legacyDir)
	if err != nil {
		t.Fatalf("newManager legacy failed: %v", err)
	}
	defer mgrLegacy.StopAll()
	if !mgrLegacy.settings.EnableTCP || mgrLegacy.settings.SchemaVersion != 3 {
		t.Fatalf("expected legacy settings to migrate enable_tcp=true schema=3, got %+v", mgrLegacy.settings)
	}

	// 2. Verify POST /api/settings persists chosen version, port & imported_chunk_mode
	st.Settings.MinecraftVersion = "1.21.130"
	st.Settings.ImportedChunkMode = "void"
	body, _ := json.Marshal(st.Settings)
	req2 := httptest.NewRequest(http.MethodPost, "/api/settings", bytes.NewReader(body))
	rec2 := httptest.NewRecorder()
	h.ServeHTTP(rec2, req2)
	if rec2.Code != http.StatusOK {
		t.Fatalf("expected 200 on /api/settings, got %d", rec2.Code)
	}
	if mgr.settings.ImportedChunkMode != "void" || mgr.settings.MinecraftVersion != "1.21.130" {
		t.Fatalf("expected settings to persist, got %+v", mgr.settings)
	}

	// 3. Verify GET /api/worlds lists default world directory
	_ = os.WriteFile(filepath.Join(tmp, "world", "levelname.txt"), []byte("Padrao PC"), 0644)
	req3 := httptest.NewRequest(http.MethodGet, "/api/worlds", nil)
	rec3 := httptest.NewRecorder()
	h.ServeHTTP(rec3, req3)
	if rec3.Code != http.StatusOK {
		t.Fatalf("expected 200 on /api/worlds, got %d", rec3.Code)
	}
	var wRes struct {
		Worlds []WorldEntry `json:"worlds"`
	}
	if err := json.Unmarshal(rec3.Body.Bytes(), &wRes); err != nil {
		t.Fatalf("decode /api/worlds: %v", err)
	}
	if len(wRes.Worlds) == 0 || wRes.Worlds[0].DisplayName != "Padrao PC" {
		t.Fatalf("unexpected worlds list: %+v", wRes.Worlds)
	}
}
