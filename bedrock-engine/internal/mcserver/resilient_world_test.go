package mcserver

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"testing"

	"github.com/df-mc/dragonfly/server/block/cube"
	"github.com/df-mc/dragonfly/server/world"
	"github.com/df-mc/dragonfly/server/world/chunk"
	"github.com/df-mc/dragonfly/server/world/mcdb"
	"github.com/df-mc/dragonfly/server/world/mcdb/leveldat"
	"github.com/df-mc/goleveldb/leveldb"
	"github.com/sandertv/gophertunnel/minecraft/nbt"

	"minehost/bedrock-engine/internal/mcserver/worldgen"
)

func copyDirForTest(t *testing.T, src, dst string) {
	t.Helper()
	err := filepath.WalkDir(src, func(path string, d os.DirEntry, err error) error {
		if err != nil {
			return err
		}
		rel, err := filepath.Rel(src, path)
		if err != nil {
			return err
		}
		target := filepath.Join(dst, rel)
		if d.IsDir() {
			return os.MkdirAll(target, 0755)
		}
		if d.Name() == "LOCK" {
			return nil
		}
		in, err := os.Open(path)
		if err != nil {
			return err
		}
		defer in.Close()
		out, err := os.Create(target)
		if err != nil {
			return err
		}
		defer out.Close()
		_, err = io.Copy(out, in)
		return err
	})
	if err != nil {
		t.Fatalf("copyDirForTest: %v", err)
	}
}

func TestProbeAEmpresaWorldChunks(t *testing.T) {
	src := filepath.Join("..", "..", "..", "pc-data", "worlds", "a_empresa")
	if _, err := os.Stat(filepath.Join(src, "level.dat")); os.IsNotExist(err) {
		t.Skip("pc-data/worlds/a_empresa not present")
	}
	dst := filepath.Join(t.TempDir(), "a_empresa")
	copyDirForTest(t, src, dst)

	if err := SanitizeLevelDat(dst); err != nil {
		t.Fatalf("SanitizeLevelDat: %v", err)
	}
	meta := ReadWorldMeta(dst)
	if !meta.IsImported || !meta.HasSeed || meta.RandomSeed != 757067636792097505 {
		t.Fatalf("unexpected ReadWorldMeta for a_empresa: %+v", meta)
	}
	if !meta.HasSpawn || meta.SpawnPos != (cube.Pos{48, 71, 113}) {
		t.Fatalf("unexpected spawn for a_empresa: %+v", meta)
	}

	world.DefaultBlockRegistry.Finalize()
	stats, err := RepairImportedWorldChunks(dst, world.DefaultBlockRegistry, nil)
	if err != nil {
		t.Fatalf("RepairImportedWorldChunks: %v", err)
	}
	if stats.TotalChunks != 112 {
		t.Fatalf("expected 112 chunks, got %d", stats.TotalChunks)
	}

	db, err := mcdb.Open(dst)
	if err != nil {
		t.Fatalf("mcdb.Open: %v", err)
	}
	defer db.Close()
	rp := NewResilientProvider(db, nil)

	iter := db.NewColumnIterator(nil)
	defer iter.Release()
	loaded := 0
	for iter.Next() {
		col, cerr := rp.LoadColumn(iter.Position(), iter.Dimension())
		if cerr != nil || col == nil {
			t.Fatalf("ResilientProvider failed chunk %v: %v", iter.Position(), cerr)
		}
		loaded++
	}
	if iter.Error() != nil {
		t.Fatalf("ColumnIterator error: %v", iter.Error())
	}
	if loaded != 112 {
		t.Fatalf("expected 112 loaded columns, got %d", loaded)
	}
	t.Logf("a_empresa verified: %d chunks ok, spawn=%v, seed=%d", loaded, meta.SpawnPos, meta.RandomSeed)
}

func TestRepairImportedWorldChunksFixesBrokenData(t *testing.T) {
	world.DefaultBlockRegistry.Finalize()
	dir := filepath.Join(t.TempDir(), "broken_map")
	if err := os.MkdirAll(filepath.Join(dir, "db"), 0755); err != nil {
		t.Fatal(err)
	}

	var ld leveldat.Data
	ld.FillDefault()
	ld.LevelName = "Mapa Importado"
	ld.Generator = 2
	ld.RandomSeed = 123456789
	ld.SpawnX, ld.SpawnY, ld.SpawnZ = 10, 5, 10
	ld.FlatWorldLayers = `{"block_layers":[{"block_name":"minecraft:bedrock","count":1},{"block_name":"minecraft:stone","count":3}]}`
	var ldf leveldat.LevelDat
	if err := ldf.Marshal(ld); err != nil {
		t.Fatal(err)
	}
	if err := ldf.WriteFile(filepath.Join(dir, "level.dat")); err != nil {
		t.Fatal(err)
	}

	meta := ReadWorldMeta(dir)
	if !meta.IsImported || meta.Generator != 2 || meta.RandomSeed != 123456789 || meta.SpawnPos != (cube.Pos{10, 5, 10}) {
		t.Fatalf("unexpected WorldMeta: %+v", meta)
	}

	ldb, err := leveldb.OpenFile(filepath.Join(dir, "db"), nil)
	if err != nil {
		t.Fatal(err)
	}

	// Chunk (0, 0): valid version, valid finalisation=2, truncated 3D biome data (only 1 section instead of 24),
	// and a subchunk containing an unknown block state "custom:magic_brick".
	ccValid := chunkCoordKey{x: 0, z: 0, dim: 0}
	_ = ldb.Put(buildChunkKey(ccValid, ','), []byte{42}, nil)
	fin2 := make([]byte, 4)
	binary.LittleEndian.PutUint32(fin2, 2)
	_ = ldb.Put(buildChunkKey(ccValid, '6'), fin2, nil)

	// Truncated 3D biomes: 512 bytes heightmap + 1 single 0-bit biome palette (5 bytes) instead of 24
	truncBiome := make([]byte, 512+5)
	truncBiome[512] = 0x00 // 0 bits per biome
	binary.LittleEndian.PutUint32(truncBiome[513:517], 1)
	_ = ldb.Put(buildChunkKey(ccValid, '+'), truncBiome, nil)

	// Subchunk v9 with 1 storage, 0 bits per block, unknown block NBT
	subBuf := bytes.NewBuffer(nil)
	_, _ = subBuf.Write([]byte{9, 1, 0, 0x00}) // ver=9, count=1, y=0, bits=0
	_ = nbt.NewEncoderWithEncoding(subBuf, nbt.LittleEndian).Encode(map[string]any{
		"name":    "custom:magic_brick",
		"states":  map[string]any{"weird": int32(1)},
		"version": int32(18168865),
	})
	subKey := append(buildChunkKey(ccValid, '/'), 0)
	_ = ldb.Put(subKey, subBuf.Bytes(), nil)

	// Dangling digp entry pointing to non-existent actor
	digpKey := make([]byte, 12)
	copy(digpKey, "digp")
	_ = ldb.Put(digpKey, []byte{1, 2, 3, 4, 5, 6, 7, 8}, nil)

	// Chunk (5, 5): unpopulated border stub (finalisation=1, no subchunks)
	ccBorder := chunkCoordKey{x: 5, z: 5, dim: 0}
	_ = ldb.Put(buildChunkKey(ccBorder, ','), []byte{42}, nil)
	fin1 := make([]byte, 4)
	binary.LittleEndian.PutUint32(fin1, 1)
	_ = ldb.Put(buildChunkKey(ccBorder, '6'), fin1, nil)
	_ = ldb.Close()

	stats, err := RepairImportedWorldChunks(dir, world.DefaultBlockRegistry, nil)
	if err != nil {
		t.Fatalf("RepairImportedWorldChunks failed: %v", err)
	}
	if stats.CleanedBorderStubs != 1 || stats.RepairedBiomes != 1 || stats.RepairedSubChunks != 1 || stats.CleanedEntities != 1 {
		t.Fatalf("unexpected repair stats: %+v", stats)
	}

	// Now mcdb.Open + LoadColumn(0,0) must succeed without error, while LoadColumn(5,5) returns ErrNotFound!
	db, err := mcdb.Open(dir)
	if err != nil {
		t.Fatalf("mcdb.Open after repair: %v", err)
	}
	defer db.Close()

	col, err := db.LoadColumn(world.ChunkPos{0, 0}, world.Overworld)
	if err != nil || col == nil {
		t.Fatalf("expected chunk (0,0) to load cleanly after repair, got err=%v", err)
	}
	if _, err := db.LoadColumn(world.ChunkPos{5, 5}, world.Overworld); err == nil {
		t.Fatalf("expected border stub (5,5) to be deleted so generator handles it")
	} else if fmt.Sprint(err) == "" {
		t.Fatal("unreachable")
	}
}

func TestFlatLayersAndVoidGenerators(t *testing.T) {
	world.DefaultBlockRegistry.Finalize()
	sp := cube.Pos{12, 80, -4}
	voidGen := worldgen.NewVoidGenerator(&sp)
	if voidGen.DefaultSpawn(world.Overworld) != sp {
		t.Fatalf("unexpected void spawn: %v", voidGen.DefaultSpawn(world.Overworld))
	}
	vc := chunk.New(world.DefaultBlockRegistry, world.Overworld.Range())
	voidGen.GenerateChunk(world.ChunkPos{0, 0}, vc)
	if vc.Block(0, 64, 0, 0) != world.DefaultBlockRegistry.AirRuntimeID() {
		t.Fatalf("expected air in void generator chunk")
	}

	flatGen := worldgen.NewForWorld(0, "flat", false, true,
		`{"block_layers":[{"block_name":"minecraft:bedrock","count":1},{"block_name":"minecraft:stone","count":2}]}`, &sp)
	fc := chunk.New(world.DefaultBlockRegistry, world.Overworld.Range())
	flatGen.GenerateChunk(world.ChunkPos{0, 0}, fc)
	if fc.Block(0, -64, 0, 0) == world.DefaultBlockRegistry.AirRuntimeID() {
		t.Fatalf("expected bedrock at y=-64 in flat layers generator")
	}
	if fc.Block(0, -62, 0, 0) == world.DefaultBlockRegistry.AirRuntimeID() {
		t.Fatalf("expected stone at y=-62 in flat layers generator")
	}
	if fc.Block(0, -61, 0, 0) != world.DefaultBlockRegistry.AirRuntimeID() {
		t.Fatalf("expected air at y=-61 in 3-layer flat generator")
	}
}
