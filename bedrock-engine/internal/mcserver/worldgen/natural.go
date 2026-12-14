package worldgen

import (
	"encoding/json"
	"hash/fnv"
	"math"
	"strconv"
	"strings"
	"sync"

	"github.com/df-mc/dragonfly/server/block"
	"github.com/df-mc/dragonfly/server/block/cube"
	"github.com/df-mc/dragonfly/server/world"
	"github.com/df-mc/dragonfly/server/world/biome"
	"github.com/df-mc/dragonfly/server/world/chunk"
)

// ParseSeed converts either a numeric string or arbitrary text into a deterministic int64 seed.
func ParseSeed(raw string) int64 {
	s := strings.TrimSpace(raw)
	if s == "" {
		return 20260405
	}
	if v, err := strconv.ParseInt(s, 10, 64); err == nil {
		return v
	}
	h := fnv.New64a()
	_, _ = h.Write([]byte(s))
	return int64(h.Sum64())
}

type blockPalette struct {
	bedrock      uint32
	deepslate    uint32
	stone        uint32
	dirt         uint32
	grass        uint32
	sand         uint32
	gravel       uint32
	water        uint32
	oakLog       uint32
	oakLeaves    uint32
	birchLog     uint32
	birchLeaves  uint32
	spruceLog    uint32
	spruceLeaves uint32
	cactus       uint32
	snow         uint32
	cobble       uint32
	planks       uint32
	torch        uint32
	coalOre      uint32
	copperOre    uint32
	ironOre      uint32
	goldOre      uint32
	redstoneOre  uint32
	lapisOre     uint32
	diamondOre   uint32
	emeraldOre   uint32
	coalDeep     uint32
	ironDeep     uint32
	goldDeep     uint32
	redstoneDeep uint32
	lapisDeep    uint32
	diamondDeep  uint32

	plainsBiome    uint32
	forestBiome    uint32
	desertBiome    uint32
	taigaBiome     uint32
	mountainBiome  uint32
	oceanBiome     uint32
}

func newPalette() blockPalette {
	br := world.DefaultBlockRegistry
	return blockPalette{
		bedrock:      br.BlockRuntimeID(block.Bedrock{}),
		deepslate:    br.BlockRuntimeID(block.Deepslate{}),
		stone:        br.BlockRuntimeID(block.Stone{}),
		dirt:         br.BlockRuntimeID(block.Dirt{}),
		grass:        br.BlockRuntimeID(block.Grass{}),
		sand:         br.BlockRuntimeID(block.Sand{}),
		gravel:       br.BlockRuntimeID(block.Gravel{}),
		water:        br.BlockRuntimeID(block.Water{Still: true, Depth: 8}),
		oakLog:       br.BlockRuntimeID(block.Log{Wood: block.OakWood(), Axis: cube.Y}),
		oakLeaves:    br.BlockRuntimeID(block.Leaves{Type: block.OakLeaves(), Persistent: false}),
		birchLog:     br.BlockRuntimeID(block.Log{Wood: block.BirchWood(), Axis: cube.Y}),
		birchLeaves:  br.BlockRuntimeID(block.Leaves{Type: block.BirchLeaves(), Persistent: false}),
		spruceLog:    br.BlockRuntimeID(block.Log{Wood: block.SpruceWood(), Axis: cube.Y}),
		spruceLeaves: br.BlockRuntimeID(block.Leaves{Type: block.SpruceLeaves(), Persistent: false}),
		cactus:       br.BlockRuntimeID(block.Cactus{}),
		snow:         br.BlockRuntimeID(block.Snow{}),
		cobble:       br.BlockRuntimeID(block.Cobblestone{}),
		planks:       br.BlockRuntimeID(block.Planks{Wood: block.OakWood()}),
		torch:        br.BlockRuntimeID(block.Torch{Facing: cube.FaceDown}),
		coalOre:      br.BlockRuntimeID(block.CoalOre{Type: block.StoneOre()}),
		copperOre:    br.BlockRuntimeID(block.CopperOre{Type: block.StoneOre()}),
		ironOre:      br.BlockRuntimeID(block.IronOre{Type: block.StoneOre()}),
		goldOre:      br.BlockRuntimeID(block.GoldOre{Type: block.StoneOre()}),
		redstoneOre:  br.BlockRuntimeID(block.RedstoneOre{Type: block.StoneOre()}),
		lapisOre:     br.BlockRuntimeID(block.LapisOre{Type: block.StoneOre()}),
		diamondOre:   br.BlockRuntimeID(block.DiamondOre{Type: block.StoneOre()}),
		emeraldOre:   br.BlockRuntimeID(block.EmeraldOre{Type: block.StoneOre()}),
		coalDeep:     br.BlockRuntimeID(block.CoalOre{Type: block.DeepslateOre()}),
		ironDeep:     br.BlockRuntimeID(block.IronOre{Type: block.DeepslateOre()}),
		goldDeep:     br.BlockRuntimeID(block.GoldOre{Type: block.DeepslateOre()}),
		redstoneDeep: br.BlockRuntimeID(block.RedstoneOre{Type: block.DeepslateOre()}),
		lapisDeep:    br.BlockRuntimeID(block.LapisOre{Type: block.DeepslateOre()}),
		diamondDeep:  br.BlockRuntimeID(block.DiamondOre{Type: block.DeepslateOre()}),

		plainsBiome:   uint32(biome.Plains{}.EncodeBiome()),
		forestBiome:   uint32(biome.Forest{}.EncodeBiome()),
		desertBiome:   uint32(biome.Desert{}.EncodeBiome()),
		taigaBiome:    uint32(biome.Taiga{}.EncodeBiome()),
		mountainBiome: uint32(biome.StonyPeaks{}.EncodeBiome()),
		oceanBiome:    uint32(biome.Ocean{}.EncodeBiome()),
	}
}

// NaturalGenerator is a fast, deterministic, low-allocation Bedrock world generator tuned for ARM mobile CPUs.
type NaturalGenerator struct {
	seed               int64
	worldType          string
	generateStructures bool
	gentleBorder       bool
	customSpawn        *cube.Pos
	palOnce            sync.Once
	pal                blockPalette
}

// New creates a world.Generator for "natural", "flat", or "island".
func New(seed int64, worldType string, generateStructures bool) *NaturalGenerator {
	return &NaturalGenerator{
		seed:               seed,
		worldType:          strings.ToLower(strings.TrimSpace(worldType)),
		generateStructures: generateStructures,
	}
}

// NewForWorld builds the appropriate world.Generator for either MineHost-created worlds or imported .mcworld maps.
func NewForWorld(seed int64, worldType string, generateStructures bool, imported bool, flatLayersJSON string, defaultSpawn *cube.Pos) world.Generator {
	wt := strings.ToLower(strings.TrimSpace(worldType))
	if imported {
		switch wt {
		case "void", "imported_void":
			return NewVoidGenerator(defaultSpawn)
		case "flat":
			return NewFlatLayersGenerator(flatLayersJSON, defaultSpawn)
		default:
			if strings.TrimSpace(flatLayersJSON) != "" && wt == "auto" {
				return NewFlatLayersGenerator(flatLayersJSON, defaultSpawn)
			}
			return &NaturalGenerator{
				seed:               seed,
				worldType:          "natural",
				generateStructures: false,
				gentleBorder:       true,
				customSpawn:        defaultSpawn,
			}
		}
	}
	return &NaturalGenerator{
		seed:               seed,
		worldType:          wt,
		generateStructures: generateStructures,
		customSpawn:        defaultSpawn,
	}
}

// VoidGenerator fills ungenerated chunks with clean air and Plains biome so imported maps (skyblock/cities)
// never sprout jarring terrain walls outside their pre-built boundaries.
type VoidGenerator struct {
	spawn *cube.Pos
}

func NewVoidGenerator(spawn *cube.Pos) *VoidGenerator {
	return &VoidGenerator{spawn: spawn}
}

func (v *VoidGenerator) GenerateChunk(_ world.ChunkPos, c *chunk.Chunk) {
	bID := uint32(biome.Plains{}.EncodeBiome())
	minY := int16(c.Range().Min())
	maxY := int16(c.Range().Max())
	for x := uint8(0); x < 16; x++ {
		for z := uint8(0); z < 16; z++ {
			for y := minY; y <= maxY; y++ {
				c.SetBiome(x, y, z, bID)
			}
		}
	}
}

func (v *VoidGenerator) DefaultSpawn(_ world.Dimension) cube.Pos {
	if v.spawn != nil {
		return *v.spawn
	}
	return cube.Pos{0, 66, 0}
}

type flatLayerSpec struct {
	BlockName string `json:"block_name"`
	Count     int    `json:"count"`
}

type flatLayersPayload struct {
	BlockLayers []flatLayerSpec `json:"block_layers"`
}

// FlatLayersGenerator builds flat world chunks matching Bedrock's FlatWorldLayers JSON.
type FlatLayersGenerator struct {
	layers []uint32
	spawn  *cube.Pos
	pal    uint32
}

func NewFlatLayersGenerator(flatLayersJSON string, spawn *cube.Pos) *FlatLayersGenerator {
	br := world.DefaultBlockRegistry
	br.Finalize()
	var parsed flatLayersPayload
	_ = json.Unmarshal([]byte(flatLayersJSON), &parsed)
	var layers []uint32
	for _, spec := range parsed.BlockLayers {
		if spec.Count <= 0 {
			continue
		}
		name := strings.TrimSpace(spec.BlockName)
		if name == "" {
			continue
		}
		if !strings.Contains(name, ":") {
			name = "minecraft:" + name
		}
		props, _ := br.DefaultProperties(name)
		rid, ok := br.StateToRuntimeID(name, props)
		if !ok {
			rid = br.BlockRuntimeID(block.Dirt{})
		}
		for i := 0; i < spec.Count && len(layers) < 384; i++ {
			layers = append(layers, rid)
		}
	}
	if len(layers) == 0 {
		layers = []uint32{
			br.BlockRuntimeID(block.Bedrock{}),
			br.BlockRuntimeID(block.Dirt{}),
			br.BlockRuntimeID(block.Dirt{}),
			br.BlockRuntimeID(block.Grass{}),
		}
	}
	return &FlatLayersGenerator{
		layers: layers,
		spawn:  spawn,
		pal:    uint32(biome.Plains{}.EncodeBiome()),
	}
}

func (f *FlatLayersGenerator) GenerateChunk(_ world.ChunkPos, c *chunk.Chunk) {
	minY := int(c.Range().Min())
	maxY := int(c.Range().Max())
	for x := uint8(0); x < 16; x++ {
		for z := uint8(0); z < 16; z++ {
			for y := minY; y <= maxY; y++ {
				c.SetBiome(x, int16(y), z, f.pal)
			}
			for i, rid := range f.layers {
				y := minY + i
				if y > maxY {
					break
				}
				c.SetBlock(x, int16(y), z, 0, rid)
			}
		}
	}
}

func (f *FlatLayersGenerator) DefaultSpawn(_ world.Dimension) cube.Pos {
	if f.spawn != nil {
		return *f.spawn
	}
	return cube.Pos{0, -64 + len(f.layers) + 1, 0}
}

func (g *NaturalGenerator) ensurePalette() {
	g.palOnce.Do(func() {
		g.pal = newPalette()
	})
}

func (g *NaturalGenerator) GenerateChunk(pos world.ChunkPos, c *chunk.Chunk) {
	g.ensurePalette()
	if g.worldType == "flat" {
		g.generateFlat(c)
		return
	}
	minY := int(c.Range().Min())
	maxY := int(c.Range().Max())
	seaLevel := 62

	var heights [16][16]int
	var biomeKinds [16][16]uint8

	for lx := uint8(0); lx < 16; lx++ {
		wx := int(pos[0])*16 + int(lx)
		for lz := uint8(0); lz < 16; lz++ {
			wz := int(pos[1])*16 + int(lz)
			surfY, bKind, bID := g.columnProfile(wx, wz, seaLevel)
			if surfY > maxY-6 {
				surfY = maxY - 6
			}
			if surfY < minY+8 {
				surfY = minY + 8
			}
			heights[lx][lz] = surfY
			biomeKinds[lx][lz] = bKind

			for y := minY; y <= maxY; y++ {
				c.SetBiome(lx, int16(y), lz, bID)
			}

			// Bedrock floor
			c.SetBlock(lx, int16(minY), lz, 0, g.pal.bedrock)
			if hash3(g.seed, wx, minY+1, wz)&3 == 0 {
				c.SetBlock(lx, int16(minY+1), lz, 0, g.pal.bedrock)
			}

			// Solid strata up to surfY
			for y := minY + 1; y <= surfY; y++ {
				if y == minY+1 && hash3(g.seed, wx, y, wz)&3 == 0 {
					continue
				}
				// Lightweight cave carving
				if y > minY+3 && y < surfY-3 && g.isCave(wx, y, wz) {
					continue
				}
				blk := g.pickBlockAt(wx, y, wz, surfY, seaLevel, bKind)
				c.SetBlock(lx, int16(y), lz, 0, blk)
			}

			// Water fill up to seaLevel
			if surfY < seaLevel {
				for y := surfY + 1; y <= seaLevel; y++ {
					c.SetBlock(lx, int16(y), lz, 0, g.pal.water)
				}
			}
		}
	}

	// Surface decoration: trees & cacti inside chunk bounds (leaves clipped safely inside chunk)
	for lx := uint8(2); lx < 14; lx++ {
		wx := int(pos[0])*16 + int(lx)
		for lz := uint8(2); lz < 14; lz++ {
			wz := int(pos[1])*16 + int(lz)
			surfY := heights[lx][lz]
			if surfY < seaLevel+1 || surfY > maxY-10 {
				continue
			}
			bKind := biomeKinds[lx][lz]
			r := hash3(g.seed^0x55AA, wx, surfY, wz)
			switch bKind {
			case 1: // Forest
				if r%31 == 0 {
					if r&1 == 0 {
						placeTree(c, lx, int16(surfY+1), lz, g.pal.oakLog, g.pal.oakLeaves, 5)
					} else {
						placeTree(c, lx, int16(surfY+1), lz, g.pal.birchLog, g.pal.birchLeaves, 5)
					}
				}
			case 0: // Plains
				if r%130 == 0 {
					placeTree(c, lx, int16(surfY+1), lz, g.pal.oakLog, g.pal.oakLeaves, 5)
				}
			case 3: // Taiga
				if r%42 == 0 {
					placeTree(c, lx, int16(surfY+1), lz, g.pal.spruceLog, g.pal.spruceLeaves, 6)
				}
			case 2: // Desert
				if r%67 == 0 {
					c.SetBlock(lx, int16(surfY+1), lz, 0, g.pal.cactus)
					c.SetBlock(lx, int16(surfY+2), lz, 0, g.pal.cactus)
				}
			}
		}
	}

	// Optional starter shelter hut near spawn or random world ruins
	if g.generateStructures && heights[8][8] >= seaLevel+1 && heights[8][8] < maxY-10 {
		if (pos[0] == 1 && pos[1] == 0) || (hash3(g.seed^0x9911, int(pos[0]), 0, int(pos[1]))%97 == 0) {
			g.placeSmallHut(c, 5, int16(heights[7][7]+1), 5)
		}
	}
}

func (g *NaturalGenerator) DefaultSpawn(_ world.Dimension) cube.Pos {
	if g.customSpawn != nil {
		return *g.customSpawn
	}
	if g.worldType == "flat" {
		return cube.Pos{0, -58, 0}
	}
	y, _, _ := g.columnProfile(0, 0, 62)
	if y < 63 {
		y = 63
	}
	return cube.Pos{0, y + 2, 0}
}

func (g *NaturalGenerator) generateFlat(c *chunk.Chunk) {
	minY := int16(c.Range().Min())
	maxY := int16(c.Range().Max())
	for x := uint8(0); x < 16; x++ {
		for z := uint8(0); z < 16; z++ {
			for y := minY; y <= maxY; y++ {
				c.SetBiome(x, y, z, g.pal.plainsBiome)
			}
			c.SetBlock(x, minY, z, 0, g.pal.bedrock)
			c.SetBlock(x, minY+1, z, 0, g.pal.dirt)
			c.SetBlock(x, minY+2, z, 0, g.pal.dirt)
			c.SetBlock(x, minY+3, z, 0, g.pal.grass)
		}
	}
}

func (g *NaturalGenerator) columnProfile(wx, wz, seaLevel int) (height int, biomeKind uint8, biomeID uint32) {
	if g.worldType == "island" {
		dist := math.Hypot(float64(wx), float64(wz))
		base := 70.0 - dist*0.32 + fbm2(g.seed, float64(wx)*0.025, float64(wz)*0.025, 3)*10.0
		h := int(math.Round(base))
		if h <= seaLevel {
			return h, 5, g.pal.oceanBiome
		}
		return h, 0, g.pal.plainsBiome
	}

	temp := fbm2(g.seed+101, float64(wx)*0.0035, float64(wz)*0.0035, 2)
	moist := fbm2(g.seed+303, float64(wx)*0.0035, float64(wz)*0.0035, 2)
	cont := fbm2(g.seed+707, float64(wx)*0.007, float64(wz)*0.007, 4)
	detail := fbm2(g.seed+909, float64(wx)*0.03, float64(wz)*0.03, 2)

	base := 64.0 + cont*22.0 + detail*5.0
	if g.gentleBorder {
		base = 64.0 + cont*8.0 + detail*2.5
	}
	switch {
	case base < float64(seaLevel-2):
		return int(math.Round(base)), 5, g.pal.oceanBiome
	case !g.gentleBorder && cont > 0.42:
		mountainBoost := (cont - 0.42) * 58.0
		return int(math.Round(base + mountainBoost)), 4, g.pal.mountainBiome
	case temp > 0.25 && moist < -0.05:
		return int(math.Round(base - 1.0)), 2, g.pal.desertBiome
	case temp < -0.22:
		return int(math.Round(base + 2.0)), 3, g.pal.taigaBiome
	case moist > 0.12:
		return int(math.Round(base + 1.5)), 1, g.pal.forestBiome
	default:
		return int(math.Round(base)), 0, g.pal.plainsBiome
	}
}

func (g *NaturalGenerator) pickBlockAt(wx, y, wz, surfY, seaLevel int, bKind uint8) uint32 {
	if y == surfY {
		if surfY <= seaLevel+1 {
			return g.pal.sand
		}
		switch bKind {
		case 2:
			return g.pal.sand
		case 4:
			if y > 96 {
				return g.pal.snow
			}
			return g.pal.stone
		case 5:
			return g.pal.gravel
		default:
			return g.pal.grass
		}
	}
	if y >= surfY-3 {
		if bKind == 2 || surfY <= seaLevel+1 {
			return g.pal.sand
		}
		if bKind == 4 && y > 90 {
			return g.pal.stone
		}
		return g.pal.dirt
	}

	isDeep := y < 0
	oreHash := hash3(g.seed^0x13572468, wx, y, wz)
	if isDeep {
		if y <= -16 && oreHash%380 == 0 {
			return g.pal.diamondDeep
		}
		if oreHash%240 == 0 {
			return g.pal.redstoneDeep
		}
		if oreHash%280 == 0 {
			return g.pal.goldDeep
		}
		if oreHash%320 == 0 {
			return g.pal.lapisDeep
		}
		if oreHash%150 == 0 {
			return g.pal.ironDeep
		}
		if oreHash%220 == 0 {
			return g.pal.coalDeep
		}
		return g.pal.deepslate
	}

	if bKind == 4 && oreHash%260 == 0 {
		return g.pal.emeraldOre
	}
	if y <= 24 && oreHash%340 == 0 {
		return g.pal.goldOre
	}
	if oreHash%125 == 0 {
		return g.pal.ironOre
	}
	if oreHash%140 == 0 {
		return g.pal.copperOre
	}
	if oreHash%85 == 0 {
		return g.pal.coalOre
	}
	return g.pal.stone
}

func (g *NaturalGenerator) isCave(wx, y, wz int) bool {
	if y < -54 {
		return false
	}
	n1 := valueNoise3(g.seed+17, float64(wx)*0.075, float64(y)*0.09, float64(wz)*0.075)
	n2 := valueNoise3(g.seed+91, float64(wx)*0.14, float64(y)*0.16, float64(wz)*0.14)
	return math.Abs(n1) < 0.085 && math.Abs(n2) < 0.14
}

func placeTree(c *chunk.Chunk, lx uint8, baseY int16, lz uint8, logID, leafID uint32, height int16) {
	for dy := int16(0); dy < height; dy++ {
		c.SetBlock(lx, baseY+dy, lz, 0, logID)
	}
	top := baseY + height - 1
	for dy := int16(-2); dy <= 1; dy++ {
		radius := 2
		if dy >= 0 {
			radius = 1
		}
		for dx := -radius; dx <= radius; dx++ {
			for dz := -radius; dz <= radius; dz++ {
				if dx == 0 && dz == 0 && dy < 1 {
					continue
				}
				if absInt(dx) == radius && absInt(dz) == radius && dy != -1 {
					continue
				}
				nx, nz := int(lx)+dx, int(lz)+dz
				if nx >= 0 && nx < 16 && nz >= 0 && nz < 16 {
					c.SetBlock(uint8(nx), top+dy, uint8(nz), 0, leafID)
				}
			}
		}
	}
}

func (g *NaturalGenerator) placeSmallHut(c *chunk.Chunk, ox uint8, oy int16, oz uint8) {
	for dx := uint8(0); dx < 5; dx++ {
		for dz := uint8(0); dz < 5; dz++ {
			c.SetBlock(ox+dx, oy-1, oz+dz, 0, g.pal.cobble)
			for dy := int16(0); dy <= 3; dy++ {
				isWall := dx == 0 || dx == 4 || dz == 0 || dz == 4
				if dy == 3 {
					c.SetBlock(ox+dx, oy+dy, oz+dz, 0, g.pal.planks)
				} else if isWall {
					if dx == 2 && dz == 0 && dy < 2 {
						continue // doorway
					}
					c.SetBlock(ox+dx, oy+dy, oz+dz, 0, g.pal.planks)
				}
			}
		}
	}
	c.SetBlock(ox+2, oy+1, oz+2, 0, g.pal.torch)
}

func fbm2(seed int64, x, z float64, octaves int) float64 {
	sum := 0.0
	amp := 1.0
	freq := 1.0
	norm := 0.0
	for i := 0; i < octaves; i++ {
		sum += valueNoise2(seed+int64(i*131), x*freq, z*freq) * amp
		norm += amp
		amp *= 0.5
		freq *= 2.0
	}
	return sum / norm
}

func valueNoise2(seed int64, x, z float64) float64 {
	xi := int(math.Floor(x))
	zi := int(math.Floor(z))
	xf := x - float64(xi)
	zf := z - float64(zi)
	u := fade(xf)
	v := fade(zf)

	a := hashFloat2(seed, xi, zi)
	b := hashFloat2(seed, xi+1, zi)
	c := hashFloat2(seed, xi, zi+1)
	d := hashFloat2(seed, xi+1, zi+1)
	return lerp(lerp(a, b, u), lerp(c, d, u), v)
}

func valueNoise3(seed int64, x, y, z float64) float64 {
	xi := int(math.Floor(x))
	yi := int(math.Floor(y))
	zi := int(math.Floor(z))
	u := fade(x - float64(xi))
	v := fade(y - float64(yi))
	w := fade(z - float64(zi))

	c000 := hashFloat3(seed, xi, yi, zi)
	c100 := hashFloat3(seed, xi+1, yi, zi)
	c010 := hashFloat3(seed, xi, yi+1, zi)
	c110 := hashFloat3(seed, xi+1, yi+1, zi)
	c001 := hashFloat3(seed, xi, yi, zi+1)
	c101 := hashFloat3(seed, xi+1, yi, zi+1)
	c011 := hashFloat3(seed, xi, yi+1, zi+1)
	c111 := hashFloat3(seed, xi+1, yi+1, zi+1)

	x00 := lerp(c000, c100, u)
	x10 := lerp(c010, c110, u)
	x01 := lerp(c001, c101, u)
	x11 := lerp(c011, c111, u)
	return lerp(lerp(x00, x10, v), lerp(x01, x11, v), w)
}

func fade(t float64) float64 { return t * t * t * (t*(t*6-15) + 10) }
func lerp(a, b, t float64) float64 { return a + t*(b-a) }

func hashFloat2(seed int64, x, z int) float64 {
	h := uint64(seed) ^ uint64(int64(x)*73856093) ^ uint64(int64(z)*19349663)
	h ^= h >> 30
	h *= 0xbf58476d1ce4e5b9
	h ^= h >> 27
	return (float64(h&0xFFFF) / 32767.5) - 1.0
}

func hashFloat3(seed int64, x, y, z int) float64 {
	h := hash3(seed, x, y, z)
	return (float64(h&0xFFFF) / 32767.5) - 1.0
}

func hash3(seed int64, x, y, z int) uint64 {
	h := uint64(seed) ^ uint64(int64(x)*73856093) ^ uint64(int64(y)*83492791) ^ uint64(int64(z)*19349663)
	h ^= h >> 30
	h *= 0xbf58476d1ce4e5b9
	h ^= h >> 27
	h *= 0x94d049bb133111eb
	h ^= h >> 31
	return h
}

func absInt(v int) int {
	if v < 0 {
		return -v
	}
	return v
}
