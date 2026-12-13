package mcserver

import (
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"strings"

	"github.com/df-mc/dragonfly/server/world/mcdb/leveldat"
)

// SanitizeLevelDat strips unknown Bedrock NBT tags (such as ".editorLevelMigrationVersion"
// added by newer Bedrock clients or Bedrock Editor) from an imported world's level.dat so
// Dragonfly's strict mcdb decoder can open the world without failing.
func SanitizeLevelDat(worldDir string) error {
	path := filepath.Join(worldDir, "level.dat")
	if _, err := os.Stat(path); os.IsNotExist(err) {
		return nil
	}
	ld, err := leveldat.ReadFile(path)
	if err != nil {
		return fmt.Errorf("read level.dat for sanitize: %w", err)
	}
	var probe leveldat.Data
	if err := ld.Unmarshal(&probe); err == nil {
		return nil
	}

	var rawMap map[string]any
	if err := ld.Unmarshal(&rawMap); err != nil {
		return fmt.Errorf("decode level.dat map: %w", err)
	}
	pruneUnknownStructKeys(rawMap, reflect.TypeOf(leveldat.Data{}))

	if err := ld.Marshal(rawMap); err != nil {
		return fmt.Errorf("re-encode sanitized level.dat: %w", err)
	}
	var verify leveldat.Data
	if err := ld.Unmarshal(&verify); err != nil {
		return fmt.Errorf("verify sanitized level.dat: %w", err)
	}

	backupPath := filepath.Join(worldDir, "level.dat.orig")
	if _, berr := os.Stat(backupPath); os.IsNotExist(berr) {
		if origBytes, rerr := os.ReadFile(path); rerr == nil {
			_ = os.WriteFile(backupPath, origBytes, 0644)
		}
	}
	return ld.WriteFile(path)
}

func pruneUnknownStructKeys(m map[string]any, structType reflect.Type) {
	if structType.Kind() == reflect.Ptr {
		structType = structType.Elem()
	}
	if structType.Kind() != reflect.Struct {
		return
	}
	allowed := make(map[string]reflect.Type, structType.NumField())
	for i := 0; i < structType.NumField(); i++ {
		f := structType.Field(i)
		if !f.IsExported() {
			continue
		}
		tag := f.Tag.Get("nbt")
		if tag == "-" {
			continue
		}
		name := strings.Split(tag, ",")[0]
		if name == "" {
			name = f.Name
		}
		allowed[name] = f.Type
	}
	for k, v := range m {
		subType, ok := allowed[k]
		if !ok {
			delete(m, k)
			continue
		}
		if subMap, isMap := v.(map[string]any); isMap && subType.Kind() == reflect.Struct {
			pruneUnknownStructKeys(subMap, subType)
		}
	}
}
