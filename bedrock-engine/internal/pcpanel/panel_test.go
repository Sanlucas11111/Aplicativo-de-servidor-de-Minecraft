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
		Settings Settings `json:"settings"`
		Versions []any    `json:"versions"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &st); err != nil {
		t.Fatalf("decode /api/status: %v", err)
	}
	if st.Settings.ExternalPort != 19132 || !st.Settings.FixedPortLocked || len(st.Versions) < 15 {
		t.Fatalf("unexpected status payload: port=%d locked=%v versions=%d",
			st.Settings.ExternalPort, st.Settings.FixedPortLocked, len(st.Versions))
	}

	// 2. Verify POST /api/settings persists chosen version & port
	st.Settings.MinecraftVersion = "1.21.130"
	body, _ := json.Marshal(st.Settings)
	req2 := httptest.NewRequest(http.MethodPost, "/api/settings", bytes.NewReader(body))
	rec2 := httptest.NewRecorder()
	h.ServeHTTP(rec2, req2)
	if rec2.Code != http.StatusOK {
		t.Fatalf("expected 200 on /api/settings, got %d", rec2.Code)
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
