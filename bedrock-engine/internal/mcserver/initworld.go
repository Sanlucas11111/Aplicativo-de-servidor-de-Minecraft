package mcserver

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"

	"github.com/df-mc/dragonfly/server"
	"github.com/df-mc/dragonfly/server/world"
	"github.com/df-mc/dragonfly/server/world/chunk"
	"github.com/df-mc/dragonfly/server/world/mcdb"

	"minehost/bedrock-engine/internal/ipc"
	"minehost/bedrock-engine/internal/mcserver/worldgen"
	"minehost/bedrock-engine/internal/memtune"
)

// InitWorld creates and pre-generates a valid Bedrock LevelDB world directory (levelname.txt,
// level.dat, db/ with 3x3 spawn chunks) using headless Dragonfly and exits cleanly.
func InitWorld(cfgPath string) error {
	raw, err := os.ReadFile(cfgPath)
	if err != nil {
		return fmt.Errorf("read init-world config: %w", err)
	}
	var cfg Config
	if err := json.Unmarshal(raw, &cfg); err != nil {
		return fmt.Errorf("decode init-world config: %w", err)
	}
	applyDefaults(&cfg)
	if cfg.MaxRamMB > 256 {
		cfg.MaxRamMB = 256
	}
	memtune.ApplyFromEnv(cfg.MaxRamMB)

	_ = os.MkdirAll(cfg.WorldDir, 0755)
	_ = os.MkdirAll(cfg.PlayersDir, 0755)
	_ = os.MkdirAll(cfg.ConfigDir, 0755)

	lvlNamePath := filepath.Join(cfg.WorldDir, "levelname.txt")
	if _, err := os.Stat(lvlNamePath); os.IsNotExist(err) {
		_ = os.WriteFile(lvlNamePath, []byte(cfg.ServerName), 0644)
	}

	logger := ipc.NewConsoleLogger()
	world.DefaultBlockRegistry.Finalize()
	worldProv, err := mcdb.Config{Log: logger}.Open(cfg.WorldDir)
	if err != nil {
		return fmt.Errorf("abrir banco LevelDB do mundo em %s: %w", cfg.WorldDir, err)
	}

	seedInt := worldgen.ParseSeed(cfg.Seed)
	gen := worldgen.New(seedInt, cfg.WorldType, cfg.GenerateStructures)

	// Pre-seed 3x3 spawn chunks directly into LevelDB so world creation immediately has terrain on disk.
	cRange := world.Overworld.Range()
	for cx := int32(-1); cx <= 1; cx++ {
		for cz := int32(-1); cz <= 1; cz++ {
			pos := world.ChunkPos{cx, cz}
			ch := chunk.New(world.DefaultBlockRegistry, cRange)
			gen.GenerateChunk(pos, ch)
			if serr := worldProv.StoreColumn(pos, world.Overworld, &chunk.Column{Chunk: ch}); serr != nil {
				_ = worldProv.Close()
				return fmt.Errorf("salvar chunk inicial (%d,%d): %w", cx, cz, serr)
			}
		}
	}

	conf := server.Config{
		Log:                     logger,
		Name:                    cfg.ServerName,
		DisableResourceBuilding: true,
		AuthDisabled:            true,
		WorldProvider:           worldProv,
		SaveInterval:            -1,
		Generator:               func(_ world.Dimension) world.Generator { return gen },
	}

	srv := conf.New()
	srv.Listen()

	w := srv.World()
	w.SetDefaultGameMode(parseGameMode(cfg.GameMode))
	w.SetDifficulty(parseDifficulty(cfg.Difficulty))
	if !cfg.Gamerules.DoDaylightCycle {
		w.StopTime()
	}
	set := worldProv.Settings()
	set.Name = cfg.ServerName
	worldProv.SaveSettings(set)
	w.Save()
	_ = srv.Close()
	_ = os.WriteFile(lvlNamePath, []byte(cfg.ServerName), 0644)
	_ = os.WriteFile(filepath.Join(cfg.WorldDir, minehostGeneratedMarker), []byte("1\n"), 0644)

	lvlDat := filepath.Join(cfg.WorldDir, "level.dat")
	info, statErr := os.Stat(lvlDat)
	if statErr != nil || info.Size() == 0 {
		return fmt.Errorf("level.dat não foi gravado em %s (%v)", cfg.WorldDir, statErr)
	}
	fmt.Printf("[MINEHOST_WORLD_READY] dir=%s seed=%d level_dat_bytes=%d\n", cfg.WorldDir, seedInt, info.Size())
	return nil
}
