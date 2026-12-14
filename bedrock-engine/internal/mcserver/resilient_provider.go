package mcserver

import (
	"bytes"
	"encoding/binary"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"strings"

	"github.com/df-mc/dragonfly/server/block/cube"
	"github.com/df-mc/dragonfly/server/world"
	"github.com/df-mc/dragonfly/server/world/chunk"
	"github.com/df-mc/dragonfly/server/world/mcdb"
	"github.com/df-mc/dragonfly/server/world/mcdb/leveldat"
	"github.com/df-mc/goleveldb/leveldb"
	"github.com/google/uuid"
	"github.com/sandertv/gophertunnel/minecraft/nbt"
)

const minehostGeneratedMarker = ".minehost_generated"

// WorldMeta summarizes metadata extracted from level.dat and manifest.json of a Bedrock world.
type WorldMeta struct {
	IsImported      bool
	IsFromTemplate  bool
	HasSeed         bool
	RandomSeed      int64
	Generator       int32 // 0=Old, 1=Infinite, 2=Flat
	FlatWorldLayers string
	SpawnPos        cube.Pos
	HasSpawn        bool
}

// WorldScanStats describes the pre-flight scan and repair performed on a world's LevelDB.
type WorldScanStats struct {
	TotalChunks        int
	RepairedSubChunks  int
	RepairedBiomes     int
	CleanedBorderStubs int
	CleanedEntities    int
}

// ReadWorldMeta reads level.dat and manifest.json to determine whether a world was imported
// and preserves its original seed, generator mode, flat layers and spawn coordinates.
func ReadWorldMeta(worldDir string) WorldMeta {
	var meta WorldMeta
	if _, err := os.Stat(filepath.Join(worldDir, minehostGeneratedMarker)); err == nil {
		meta.IsImported = false
	} else if _, err := os.Stat(filepath.Join(worldDir, "level.dat")); err == nil {
		meta.IsImported = true
	}

	if mf, err := os.ReadFile(filepath.Join(worldDir, "manifest.json")); err == nil {
		if strings.Contains(strings.ToLower(string(mf)), "world_template") {
			meta.IsFromTemplate = true
		}
	}

	ldPath := filepath.Join(worldDir, "level.dat")
	ld, err := leveldat.ReadFile(ldPath)
	if err != nil {
		return meta
	}

	var raw map[string]any
	if err := ld.Unmarshal(&raw); err == nil {
		if seed, ok := anyToInt64(raw["RandomSeed"]); ok && seed != 0 {
			meta.RandomSeed = seed
			meta.HasSeed = true
		}
		if gen, ok := anyToInt64(raw["Generator"]); ok {
			meta.Generator = int32(gen)
		}
		if fl, ok := raw["FlatWorldLayers"].(string); ok {
			meta.FlatWorldLayers = fl
		}
		if tpl, ok := anyToBool(raw["isFromWorldTemplate"]); ok && tpl {
			meta.IsFromTemplate = true
		}
		sx, okX := anyToInt64(raw["SpawnX"])
		sy, okY := anyToInt64(raw["SpawnY"])
		sz, okZ := anyToInt64(raw["SpawnZ"])
		if okX && okY && okZ {
			meta.SpawnPos = cube.Pos{int(sx), int(sy), int(sz)}
			meta.HasSpawn = true
		}
	}
	return meta
}

func anyToInt64(v any) (int64, bool) {
	switch t := v.(type) {
	case int64:
		return t, true
	case int32:
		return int64(t), true
	case int16:
		return int64(t), true
	case int8:
		return int64(t), true
	case uint8:
		return int64(t), true
	case int:
		return int64(t), true
	default:
		return 0, false
	}
}

func anyToBool(v any) (bool, bool) {
	switch t := v.(type) {
	case bool:
		return t, true
	case uint8:
		return t != 0, true
	case int8:
		return t != 0, true
	case int32:
		return t != 0, true
	default:
		return false, false
	}
}

type chunkCoordKey struct {
	x   int32
	z   int32
	dim int32
}

// RepairImportedWorldChunks scans a Bedrock world LevelDB before Dragonfly opens it and repairs
// common Bedrock/PocketMine/Add-on quirks that cause chunk void holes ("chunks recortados"):
//   - unfinalised empty border stubs (Finalisation < 2 with no/air subchunks),
//   - truncated Data3D biome sections (missing trailing 0xfe repeat-biome bytes),
//   - unknown/newer/custom block states in subchunk palettes,
//   - out-of-range version-9 subchunks,
//   - dangling actorprefix references in digp and corrupt block entity/tick entries.
func RepairImportedWorldChunks(worldDir string, blocks world.BlockRegistry, log *slog.Logger) (WorldScanStats, error) {
	var stats WorldScanStats
	dbPath := filepath.Join(worldDir, "db")
	if _, err := os.Stat(dbPath); os.IsNotExist(err) {
		return stats, nil
	}
	if blocks == nil {
		blocks = world.DefaultBlockRegistry
	}
	if wb, ok := blocks.(interface{ Finalize() }); ok {
		wb.Finalize()
	}

	ldb, err := leveldb.OpenFile(dbPath, nil)
	if err != nil {
		return stats, err
	}
	defer ldb.Close()

	chunkCoords := make(map[chunkCoordKey]struct{})
	finMap := make(map[chunkCoordKey]int32)
	subChunkKeys := make(map[chunkCoordKey][][]byte)

	var biomeKeysToCheck [][]byte
	var subKeysToCheck [][]byte
	var digpKeys [][]byte
	var blockEntityKeys [][]byte
	var pendingTickKeys [][]byte

	it := ldb.NewIterator(nil, nil)
	for it.Next() {
		k := append([]byte(nil), it.Key()...)
		v := it.Value()
		kLen := len(k)
		if kLen == 9 || kLen == 13 {
			x := int32(binary.LittleEndian.Uint32(k[0:4]))
			z := int32(binary.LittleEndian.Uint32(k[4:8]))
			dim := int32(0)
			if kLen == 13 {
				dim = int32(binary.LittleEndian.Uint32(k[8:12]))
			}
			cc := chunkCoordKey{x: x, z: z, dim: dim}
			switch k[kLen-1] {
			case ',', 'v': // keyVersion / keyVersionOld
				chunkCoords[cc] = struct{}{}
			case '6': // keyFinalisation
				if len(v) == 4 {
					finMap[cc] = int32(binary.LittleEndian.Uint32(v))
				}
			case '+': // key3DData
				biomeKeysToCheck = append(biomeKeysToCheck, k)
			case '1': // keyBlockEntities
				blockEntityKeys = append(blockEntityKeys, k)
			case '3': // keyPendingScheduledTicks
				pendingTickKeys = append(pendingTickKeys, k)
			}
		} else if (kLen == 10 || kLen == 14) && k[kLen-2] == '/' {
			x := int32(binary.LittleEndian.Uint32(k[0:4]))
			z := int32(binary.LittleEndian.Uint32(k[4:8]))
			dim := int32(0)
			if kLen == 14 {
				dim = int32(binary.LittleEndian.Uint32(k[8:12]))
			}
			cc := chunkCoordKey{x: x, z: z, dim: dim}
			subChunkKeys[cc] = append(subChunkKeys[cc], k)
			subKeysToCheck = append(subKeysToCheck, k)
		} else if bytes.HasPrefix(k, []byte("digp")) && (kLen == 12 || kLen == 16) {
			digpKeys = append(digpKeys, k)
		}
	}
	it.Release()
	if err := it.Error(); err != nil {
		return stats, err
	}
	stats.TotalChunks = len(chunkCoords)

	batch := new(leveldb.Batch)
	deletedChunks := make(map[chunkCoordKey]bool)

	// 1. Remove unpopulated Bedrock border stubs (Finalisation < 2 with no real blocks)
	for cc := range chunkCoords {
		fin, hasFin := finMap[cc]
		if !hasFin || fin >= 2 {
			continue
		}
		subs := subChunkKeys[cc]
		if len(subs) == 0 || areSubChunksEmpty(ldb, subs) {
			deletedChunks[cc] = true
			for _, tag := range []byte{',', 'v', '6', '+', '-', ';', '|', '1', '2', '3'} {
				batch.Delete(buildChunkKey(cc, tag))
			}
			for _, sk := range subs {
				batch.Delete(sk)
			}
			stats.CleanedBorderStubs++
		}
	}

	// 2. Repair truncated 3D biome data (key3DData)
	for _, k := range biomeKeysToCheck {
		cc := parseChunkCoordKey(k)
		if deletedChunks[cc] {
			continue
		}
		dim, ok := world.DimensionByID(int(cc.dim))
		if !ok || dim == nil {
			continue
		}
		v, gerr := ldb.Get(k, nil)
		if gerr != nil || len(v) <= 512 {
			continue
		}
		if _, derr := chunk.DiskDecode(blocks, chunk.SerialisedData{Biomes: v[512:]}, dim.Range()); derr != nil {
			repaired, fixed := repair3DBiomeBlob(blocks, v, dim.Range())
			if fixed {
				batch.Put(k, repaired)
				stats.RepairedBiomes++
			}
		}
	}

	// 3. Repair subchunks with unknown/addon block states or out-of-range version-9 indices
	bpe := chunk.BlockPaletteEncoding{Blocks: blocks}
	for _, k := range subKeysToCheck {
		cc := parseChunkCoordKey(k)
		if deletedChunks[cc] {
			continue
		}
		dim, ok := world.DimensionByID(int(cc.dim))
		if !ok || dim == nil {
			continue
		}
		v, gerr := ldb.Get(k, nil)
		if gerr != nil || len(v) == 0 {
			continue
		}
		if isSubChunkOutOfRange(v, dim.Range()) {
			batch.Delete(k)
			stats.RepairedSubChunks++
			continue
		}
		subList := make([][]byte, (dim.Range().Height()>>4)+1)
		subList[0] = v
		if _, derr := chunk.DiskDecode(blocks, chunk.SerialisedData{SubChunks: subList}, dim.Range()); derr != nil {
			if fixedBytes, changed := repairSubChunkBytes(v, bpe, dim.Range()); changed {
				batch.Put(k, fixedBytes)
				stats.RepairedSubChunks++
			} else if log != nil {
				log.Debug("subchunk decode fallback delete", "chunk_x", cc.x, "chunk_z", cc.z, "err", derr)
			}
		}
	}

	// 4. Prune dangling digp entity IDs pointing to missing actorprefix entries
	for _, k := range digpKeys {
		rawIDs, gerr := ldb.Get(k, nil)
		if gerr != nil || len(rawIDs)%8 != 0 {
			continue
		}
		kept := make([]byte, 0, len(rawIDs))
		removed := 0
		for i := 0; i < len(rawIDs); i += 8 {
			idBytes := rawIDs[i : i+8]
			actorKey := append([]byte("actorprefix"), idBytes...)
			if has, herr := ldb.Has(actorKey, nil); herr == nil && has {
				kept = append(kept, idBytes...)
			} else {
				removed++
			}
		}
		if removed > 0 {
			if len(kept) == 0 {
				batch.Delete(k)
			} else {
				batch.Put(k, kept)
			}
			stats.CleanedEntities += removed
		}
	}

	// 5. Prune corrupt block entity / scheduled tick payloads that prevent LoadColumn
	for _, k := range blockEntityKeys {
		cc := parseChunkCoordKey(k)
		if deletedChunks[cc] {
			continue
		}
		v, gerr := ldb.Get(k, nil)
		if gerr != nil {
			continue
		}
		if cleaned, changed := sanitizeAppendedNBT(v); changed {
			if len(cleaned) == 0 {
				batch.Delete(k)
			} else {
				batch.Put(k, cleaned)
			}
		}
	}
	for _, k := range pendingTickKeys {
		cc := parseChunkCoordKey(k)
		if deletedChunks[cc] {
			continue
		}
		v, gerr := ldb.Get(k, nil)
		if gerr != nil {
			continue
		}
		var m struct {
			CurrentTick int32            `nbt:"currentTick"`
			TickList    []map[string]any `nbt:"tickList"`
		}
		if nbt.UnmarshalEncoding(v, &m, nbt.LittleEndian) != nil {
			batch.Delete(k)
		}
	}

	if batch.Len() > 0 {
		if err := ldb.Write(batch, nil); err != nil {
			return stats, err
		}
	}
	return stats, nil
}

func parseChunkCoordKey(k []byte) chunkCoordKey {
	x := int32(binary.LittleEndian.Uint32(k[0:4]))
	z := int32(binary.LittleEndian.Uint32(k[4:8]))
	dim := int32(0)
	if len(k) == 13 || len(k) == 14 {
		dim = int32(binary.LittleEndian.Uint32(k[8:12]))
	}
	return chunkCoordKey{x: x, z: z, dim: dim}
}

func buildChunkKey(cc chunkCoordKey, tag byte) []byte {
	if cc.dim == 0 {
		b := make([]byte, 9)
		binary.LittleEndian.PutUint32(b[0:4], uint32(cc.x))
		binary.LittleEndian.PutUint32(b[4:8], uint32(cc.z))
		b[8] = tag
		return b
	}
	b := make([]byte, 13)
	binary.LittleEndian.PutUint32(b[0:4], uint32(cc.x))
	binary.LittleEndian.PutUint32(b[4:8], uint32(cc.z))
	binary.LittleEndian.PutUint32(b[8:12], uint32(cc.dim))
	b[12] = tag
	return b
}

func areSubChunksEmpty(ldb *leveldb.DB, keys [][]byte) bool {
	for _, k := range keys {
		v, err := ldb.Get(k, nil)
		if err != nil || len(v) == 0 {
			continue
		}
		if !bytes.Contains(v, []byte("minecraft:air")) {
			return false
		}
		// If it contains more than 1 palette entry or any non-air block, assume non-empty.
		if bytes.Count(v, []byte("minecraft:")) > 1 {
			return false
		}
	}
	return true
}

func repair3DBiomeBlob(blocks world.BlockRegistry, full []byte, r cube.Range) ([]byte, bool) {
	maxSubs := (r.Height() >> 4) + 1
	cand := append([]byte(nil), full...)
	for i := 0; i < maxSubs; i++ {
		cand = append(cand, 0x7f<<1) // disk encoding repeat-previous-biome flag
		if _, err := chunk.DiskDecode(blocks, chunk.SerialisedData{Biomes: cand[512:]}, r); err == nil {
			return cand, true
		}
	}
	// Fallback: encode clean uniform plains biomes
	fresh := chunk.New(blocks, r)
	encoded := chunk.EncodeBiomes(fresh, chunk.DiskEncoding)
	out := make([]byte, 512+len(encoded))
	copy(out[:512], full[:512])
	copy(out[512:], encoded)
	if _, err := chunk.DiskDecode(blocks, chunk.SerialisedData{Biomes: out[512:]}, r); err == nil {
		return out, true
	}
	return nil, false
}

func isSubChunkOutOfRange(v []byte, r cube.Range) bool {
	if len(v) >= 3 && v[0] == 9 {
		idx := int(int8(v[2]) - int8(r[0]>>4))
		maxSubs := (r.Height() >> 4) + 1
		return idx < 0 || idx >= maxSubs
	}
	return false
}

func paletteUint32Count(bits byte) (int, bool) {
	switch bits {
	case 0:
		return 0, true
	case 1, 2, 4, 8, 16:
		return 4096 / (32 / int(bits)), true
	case 3, 5, 6:
		return (4096 / (32 / int(bits))) + 1, true
	default:
		return 0, false
	}
}

func repairSubChunkBytes(src []byte, bpe chunk.BlockPaletteEncoding, r cube.Range) ([]byte, bool) {
	if len(src) < 2 {
		return nil, false
	}
	buf := bytes.NewBuffer(src)
	out := bytes.NewBuffer(make([]byte, 0, len(src)))

	ver, err := buf.ReadByte()
	if err != nil {
		return nil, false
	}
	_ = out.WriteByte(ver)

	storageCount := byte(1)
	switch ver {
	case 1:
		storageCount = 1
	case 8, 9:
		sc, err := buf.ReadByte()
		if err != nil {
			return nil, false
		}
		storageCount = sc
		_ = out.WriteByte(sc)
		if ver == 9 {
			uIdx, err := buf.ReadByte()
			if err != nil {
				return nil, false
			}
			_ = out.WriteByte(uIdx)
		}
	default:
		return nil, false
	}

	changed := false
	for s := byte(0); s < storageCount; s++ {
		header, err := buf.ReadByte()
		if err != nil {
			return nil, false
		}
		bits := header >> 1
		if bits == 0x7f {
			_ = out.WriteByte(header)
			continue
		}
		u32Count, ok := paletteUint32Count(bits)
		if !ok {
			return nil, false
		}
		idxBytes := buf.Next(u32Count * 4)
		if len(idxBytes) != u32Count*4 {
			return nil, false
		}
		_ = out.WriteByte(bits << 1)
		_, _ = out.Write(idxBytes)

		paletteCount := uint32(1)
		if bits != 0 {
			if err := binary.Read(buf, binary.LittleEndian, &paletteCount); err != nil || paletteCount == 0 {
				return nil, false
			}
			_ = binary.Write(out, binary.LittleEndian, paletteCount)
		}

		enc := nbt.NewEncoderWithEncoding(out, nbt.LittleEndian)
		dec := nbt.NewDecoderWithEncoding(buf, nbt.LittleEndian)
		for p := uint32(0); p < paletteCount; p++ {
			var entry map[string]any
			if err := dec.Decode(&entry); err != nil {
				return nil, false
			}
			if _, derr := bpe.DecodeBlockState(entry); derr != nil {
				name, _ := entry["name"].(string)
				entry = fallbackBlockEntry(name)
				changed = true
			}
			if err := enc.Encode(entry); err != nil {
				return nil, false
			}
		}
	}

	if !changed {
		return nil, false
	}
	repaired := out.Bytes()
	subList := make([][]byte, (r.Height()>>4)+1)
	subList[0] = repaired
	if _, err := chunk.DiskDecode(bpe.Blocks, chunk.SerialisedData{SubChunks: subList}, r); err != nil {
		return nil, false
	}
	return repaired, true
}

func fallbackBlockEntry(name string) map[string]any {
	lower := strings.ToLower(name)
	fallback := "minecraft:air"
	switch {
	case strings.Contains(lower, "water"):
		fallback = "minecraft:water"
		return map[string]any{
			"name":    fallback,
			"states":  map[string]any{"liquid_depth": int32(0)},
			"version": chunk.CurrentBlockVersion,
		}
	case strings.Contains(lower, "grass_block") || strings.Contains(lower, "turf"):
		fallback = "minecraft:grass_block"
	case strings.Contains(lower, "dirt") || strings.Contains(lower, "soil"):
		fallback = "minecraft:dirt"
	case strings.Contains(lower, "sand"):
		fallback = "minecraft:sand"
	case strings.Contains(lower, "plank") || strings.Contains(lower, "wood") || strings.Contains(lower, "timber"):
		fallback = "minecraft:oak_planks"
	case strings.Contains(lower, "glass"):
		fallback = "minecraft:glass"
	case strings.Contains(lower, "stone") || strings.Contains(lower, "brick") || strings.Contains(lower, "concrete") ||
		strings.Contains(lower, "wall") || strings.Contains(lower, "ore") || strings.Contains(lower, "slab"):
		fallback = "minecraft:stone"
	}
	return map[string]any{
		"name":    fallback,
		"states":  map[string]any{},
		"version": chunk.CurrentBlockVersion,
	}
}

func sanitizeAppendedNBT(data []byte) ([]byte, bool) {
	if len(data) == 0 {
		return nil, false
	}
	buf := bytes.NewBuffer(data)
	dec := nbt.NewDecoderWithEncoding(buf, nbt.LittleEndian)
	out := bytes.NewBuffer(nil)
	enc := nbt.NewEncoderWithEncoding(out, nbt.LittleEndian)
	changed := false
	for buf.Len() > 0 {
		var m map[string]any
		if err := dec.Decode(&m); err != nil {
			changed = true
			break
		}
		_ = enc.Encode(m)
	}
	if !changed {
		return data, false
	}
	return out.Bytes(), true
}

// ResilientProvider wraps *mcdb.DB so transient chunk decode errors in imported worlds log a warning
// and trigger clean regeneration (leveldb.ErrNotFound) instead of leaving Dragonfly void holes.
type ResilientProvider struct {
	inner *mcdb.DB
	log   *slog.Logger
}

var _ world.Provider = (*ResilientProvider)(nil)

func NewResilientProvider(inner *mcdb.DB, log *slog.Logger) *ResilientProvider {
	return &ResilientProvider{inner: inner, log: log}
}

func (p *ResilientProvider) Settings() *world.Settings {
	return p.inner.Settings()
}

func (p *ResilientProvider) SaveSettings(s *world.Settings) {
	p.inner.SaveSettings(s)
}

func (p *ResilientProvider) LoadPlayerSpawnPosition(id uuid.UUID) (cube.Pos, bool, error) {
	return p.inner.LoadPlayerSpawnPosition(id)
}

func (p *ResilientProvider) SavePlayerSpawnPosition(id uuid.UUID, pos cube.Pos) error {
	return p.inner.SavePlayerSpawnPosition(id, pos)
}

func (p *ResilientProvider) LoadColumn(pos world.ChunkPos, dim world.Dimension) (*chunk.Column, error) {
	col, err := p.inner.LoadColumn(pos, dim)
	if err != nil {
		if errors.Is(err, leveldb.ErrNotFound) {
			return nil, err
		}
		if p.log != nil {
			p.log.Warn("chunk corrompido regenerado automaticamente", "x", pos[0], "z", pos[1], "dim", fmt.Sprint(dim), "err", err)
		}
		return nil, leveldb.ErrNotFound
	}
	return col, nil
}

func (p *ResilientProvider) StoreColumn(pos world.ChunkPos, dim world.Dimension, col *chunk.Column) error {
	return p.inner.StoreColumn(pos, dim, col)
}

func (p *ResilientProvider) Close() error {
	return p.inner.Close()
}
