package bedrocknet

import (
	"fmt"
	"strings"

	"github.com/df-mc/dragonfly/server/world"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/shawtymarco/go-multiversion/mapping"
	"github.com/shawtymarco/go-multiversion/protocols/v1_21_100"
	"github.com/shawtymarco/go-multiversion/protocols/v1_21_110"
	"github.com/shawtymarco/go-multiversion/protocols/v1_21_130"
	"github.com/shawtymarco/go-multiversion/protocols/v1_21_40"
	"github.com/shawtymarco/go-multiversion/protocols/v1_21_50"
	"github.com/shawtymarco/go-multiversion/protocols/v1_26_0"
	"github.com/shawtymarco/go-multiversion/protocols/v1_26_10"
	"github.com/shawtymarco/go-multiversion/protocols/v1_26_20"
	"github.com/shawtymarco/go-multiversion/protocols/v1_26_30"
	"github.com/shawtymarco/go-multiversion/protocols/v1_26_44"
	"github.com/shawtymarco/go-multiversion/protocols/v1_26_45"
	"github.com/shawtymarco/go-multiversion/protocols/v1_26_50"
	"github.com/shawtymarco/go-multiversion/protocols/v1_26_60"
)

// VersionInfo describes a selectable Bedrock Edition protocol target.
type VersionInfo struct {
	ID            string `json:"id"`
	Label         string `json:"label"`
	ProtocolID    int    `json:"protocol_id"`
	AdvertisedVer string `json:"advertised_ver"`
}

type versionEntry struct {
	info    VersionInfo
	factory func(mapping.BlockRegistry) (minecraft.Protocol, error)
}

var legacyEntries = []versionEntry{
	{VersionInfo{"1.26.60", "Bedrock 1.26.60", 2225, "1.26.60"}, v1_26_60.NewWithBlockRegistry},
	{VersionInfo{"1.26.50", "Bedrock 1.26.50 – 1.26.52", 2193, "1.26.50"}, v1_26_50.NewWithBlockRegistry},
	{VersionInfo{"1.26.45", "Bedrock 1.26.45", 2169, "1.26.45"}, v1_26_45.NewWithBlockRegistry},
	{VersionInfo{"1.26.40", "Bedrock 1.26.40 – 1.26.44", 2168, "1.26.40"}, v1_26_44.NewWithBlockRegistry},
	{VersionInfo{"1.26.30", "Bedrock 1.26.30 – 1.26.36", 1001, "1.26.30"}, v1_26_30.NewWithBlockRegistry},
	{VersionInfo{"1.26.20", "Bedrock 1.26.20 – 1.26.23", 975, "1.26.20"}, v1_26_20.NewWithBlockRegistry},
	{VersionInfo{"1.26.10", "Bedrock 1.26.10 – 1.26.14", 944, "1.26.10"}, v1_26_10.NewWithBlockRegistry},
	{VersionInfo{"1.26.0", "Bedrock 1.26.0 – 1.26.3", 924, "1.26.0"}, v1_26_0.NewWithBlockRegistry},
	{VersionInfo{"1.21.130", "Bedrock 1.21.130 – 1.21.132", 898, "1.21.130"}, v1_21_130.NewWithBlockRegistry},
	{VersionInfo{"1.21.110", "Bedrock 1.21.110 – 1.21.114", 844, "1.21.110"}, v1_21_110.NewWithBlockRegistry},
	{VersionInfo{"1.21.100", "Bedrock 1.21.100 – 1.21.102", 827, "1.21.100"}, v1_21_100.NewWithBlockRegistry},
	{VersionInfo{"1.21.50", "Bedrock 1.21.50 – 1.21.51", 766, "1.21.50"}, v1_21_50.NewWithBlockRegistry},
	{VersionInfo{"1.21.40", "Bedrock 1.21.40 – 1.21.44 (Mais antiga)", 748, "1.21.40"}, v1_21_40.NewWithBlockRegistry},
}

// CatalogVersions returns all user-selectable Bedrock versions from newest to oldest.
func CatalogVersions() []VersionInfo {
	out := []VersionInfo{
		{ID: "1.26.70", Label: "Bedrock 1.26.70 (Mais recente • Leve)", ProtocolID: protocol.CurrentProtocol, AdvertisedVer: protocol.CurrentVersion},
		{ID: "auto_1_26", Label: "Multi-Versão 1.26.x (1.26.0 até 1.26.70)", ProtocolID: protocol.CurrentProtocol, AdvertisedVer: protocol.CurrentVersion},
		{ID: "auto_all", Label: "Multi-Versão Completo (1.21.40 até 1.26.70)", ProtocolID: protocol.CurrentProtocol, AdvertisedVer: protocol.CurrentVersion},
	}
	for _, e := range legacyEntries {
		out = append(out, e.info)
	}
	return out
}

// ResolveProtocols configures AcceptedProtocols lazily for the selected version string.
// For "1.26.70" (or empty) it allocates zero extra adapters so LG K40S RAM stays minimal.
// For a single older version it allocates ONLY that version's block/item mapping.
func ResolveProtocols(selection string, blocks world.BlockRegistry) (accepted []minecraft.Protocol, advProto int, advVer string, ramFloorMB int, err error) {
	if blocks != nil {
		blocks.Finalize()
	}
	sel := strings.TrimSpace(strings.ToLower(selection))
	if sel == "" || sel == "1.26.70" || sel == "latest" {
		return nil, protocol.CurrentProtocol, protocol.CurrentVersion, 0, nil
	}

	if sel == "auto_1_26" || sel == "auto_all" {
		minProto := 748
		ramFloor := 260
		if sel == "auto_1_26" {
			minProto = 924
			ramFloor = 180
		}
		for _, entry := range legacyEntries {
			if entry.info.ProtocolID < minProto {
				continue
			}
			p, perr := entry.factory(blocks)
			if perr != nil {
				return nil, 0, "", 0, fmt.Errorf("carregar protocolo %s: %w", entry.info.ID, perr)
			}
			accepted = append(accepted, p)
		}
		return accepted, protocol.CurrentProtocol, protocol.CurrentVersion, ramFloor, nil
	}

	for _, entry := range legacyEntries {
		if entry.info.ID == sel {
			p, perr := entry.factory(blocks)
			if perr != nil {
				return nil, 0, "", 0, fmt.Errorf("carregar protocolo %s: %w", entry.info.ID, perr)
			}
			return []minecraft.Protocol{p}, entry.info.ProtocolID, entry.info.AdvertisedVer, 96, nil
		}
	}

	return nil, 0, "", 0, fmt.Errorf("versão Bedrock desconhecida: %q", selection)
}
