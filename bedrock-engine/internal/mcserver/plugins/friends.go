package plugins

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"

	"github.com/df-mc/dragonfly/server"
	"github.com/df-mc/dragonfly/server/item"
	"github.com/df-mc/dragonfly/server/player"
	"github.com/df-mc/dragonfly/server/world"
	"github.com/go-gl/mathgl/mgl64"
)

// PluginSettings configures the built-in lightweight friends plugins loaded from plugins/plugins.json.
type PluginSettings struct {
	FriendsEssentials bool     `json:"friends_essentials"`
	StarterKit        bool     `json:"starter_kit"`
	SpawnProtection   bool     `json:"spawn_protection"`
	SpawnProtectRad   int      `json:"spawn_protect_radius"`
	AutoBroadcaster   bool     `json:"auto_broadcaster"`
	BroadcastMessages []string `json:"broadcast_messages"`
	WelcomeMotd       bool     `json:"welcome_motd"`
	WelcomeMessage    string   `json:"welcome_message"`
}

func DefaultSettings() PluginSettings {
	return PluginSettings{
		FriendsEssentials: true,
		StarterKit:        true,
		SpawnProtection:   false,
		SpawnProtectRad:   12,
		AutoBroadcaster:   false,
		BroadcastMessages: []string{"§a[MineHost] §fUse !sethome, !home, !spawn e !tpa <amigo> no chat!"},
		WelcomeMotd:       true,
		WelcomeMessage:    "§aBem-vindo ao mundo! §7Digite §e!ajuda §7para comandos de amigos.",
	}
}

func LoadSettings(pluginsDir string) PluginSettings {
	s := DefaultSettings()
	path := filepath.Join(pluginsDir, "plugins.json")
	if b, err := os.ReadFile(path); err == nil {
		_ = json.Unmarshal(b, &s)
	}
	return s
}

// FriendsManager provides homes, teleport requests, and starter kits without external JVM overhead.
type FriendsManager struct {
	Settings PluginSettings
	mu       sync.Mutex
	homes    map[string]mgl64.Vec3
	tpaReq   map[string]string
	kitsGiven map[string]bool
	homesPath string
	kitsPath  string
}

func NewFriendsManager(pluginsDir string, settings PluginSettings) *FriendsManager {
	_ = os.MkdirAll(pluginsDir, 0755)
	fm := &FriendsManager{
		Settings:  settings,
		homes:     make(map[string]mgl64.Vec3),
		tpaReq:    make(map[string]string),
		kitsGiven: make(map[string]bool),
		homesPath: filepath.Join(pluginsDir, "homes.json"),
		kitsPath:  filepath.Join(pluginsDir, "kits_given.json"),
	}
	if b, err := os.ReadFile(fm.homesPath); err == nil {
		_ = json.Unmarshal(b, &fm.homes)
	}
	if b, err := os.ReadFile(fm.kitsPath); err == nil {
		_ = json.Unmarshal(b, &fm.kitsGiven)
	}
	return fm
}

func (fm *FriendsManager) OnPlayerJoin(p *player.Player) {
	if fm.Settings.WelcomeMotd && strings.TrimSpace(fm.Settings.WelcomeMessage) != "" {
		p.Message(fm.Settings.WelcomeMessage)
	}
	if fm.Settings.StarterKit {
		key := strings.ToLower(p.Name())
		fm.mu.Lock()
		already := fm.kitsGiven[key]
		if !already {
			fm.kitsGiven[key] = true
			if b, err := json.MarshalIndent(fm.kitsGiven, "", "  "); err == nil {
				_ = os.WriteFile(fm.kitsPath, b, 0644)
			}
		}
		fm.mu.Unlock()
		if !already {
			_, _ = p.Inventory().AddItem(item.NewStack(item.Pickaxe{Tier: item.ToolTierStone}, 1))
			_, _ = p.Inventory().AddItem(item.NewStack(item.Axe{Tier: item.ToolTierStone}, 1))
			_, _ = p.Inventory().AddItem(item.NewStack(item.Bread{}, 8))
			p.Message("§e[StarterKit] §fVocê recebeu ferramentas de pedra e 8 pães!")
		}
	}
}

// HandleChatCommand processes friend commands (!ajuda, !spawn, !sethome, !home, !tpa, !tpaccept) safely.
// Returns true if the message was handled as a command.
func (fm *FriendsManager) HandleChatCommand(srv *server.Server, p *player.Player, msg string) bool {
	if !fm.Settings.FriendsEssentials {
		return false
	}
	trimmed := strings.TrimSpace(msg)
	if !strings.HasPrefix(trimmed, "!") {
		return false
	}
	parts := strings.Fields(trimmed)
	cmdName := strings.ToLower(parts[0])
	switch cmdName {
	case "!ajuda", "!help":
		p.Message("§eComandos de Amigos: §f!spawn, !sethome, !home, !tpa <jogador>, !tpaccept")
		return true
	case "!spawn":
		sp := p.Tx().World().Spawn().Vec3Centre()
		p.Teleport(sp)
		p.Message("§aTeleportado para o spawn!")
		return true
	case "!sethome":
		pos := p.Position()
		key := strings.ToLower(p.Name())
		fm.mu.Lock()
		fm.homes[key] = pos
		if b, err := json.MarshalIndent(fm.homes, "", "  "); err == nil {
			_ = os.WriteFile(fm.homesPath, b, 0644)
		}
		fm.mu.Unlock()
		p.Message(fmt.Sprintf("§aCasa salva em (%.0f, %.0f, %.0f)!", pos.X(), pos.Y(), pos.Z()))
		return true
	case "!home":
		key := strings.ToLower(p.Name())
		fm.mu.Lock()
		pos, ok := fm.homes[key]
		fm.mu.Unlock()
		if !ok {
			p.Message("§cVocê ainda não salvou sua casa. Use !sethome.")
			return true
		}
		p.Teleport(pos)
		p.Message("§aTeleportado para sua casa!")
		return true
	case "!tpa":
		if len(parts) < 2 {
			p.Message("§cUso: !tpa <nome_do_amigo>")
			return true
		}
		targetName := parts[1]
		h, ok := srv.PlayerByName(targetName)
		if !ok {
			p.Message("§cJogador não encontrado online: " + targetName)
			return true
		}
		fm.mu.Lock()
		fm.tpaReq[strings.ToLower(targetName)] = p.Name()
		fm.mu.Unlock()
		player.Do(h, func(_ *world.Tx, target *player.Player) {
			target.Message("§e" + p.Name() + " §fpediu teleporte até você! Digite §a!tpaccept §fpara aceitar.")
		})
		p.Message("§aPedido de teleporte enviado para " + targetName + ".")
		return true
	case "!tpaccept":
		myKey := strings.ToLower(p.Name())
		fm.mu.Lock()
		requesterName, ok := fm.tpaReq[myKey]
		if ok {
			delete(fm.tpaReq, myKey)
		}
		fm.mu.Unlock()
		if !ok {
			p.Message("§cNenhum pedido de teleporte pendente.")
			return true
		}
		dest := p.Position()
		reqHandle, found := srv.PlayerByName(requesterName)
		if !found {
			p.Message("§c" + requesterName + " não está mais online.")
			return true
		}
		player.Do(reqHandle, func(_ *world.Tx, reqP *player.Player) {
			reqP.Teleport(dest)
			reqP.Message("§aTeleporte aceito! Indo até " + p.Name() + ".")
		})
		p.Message("§aVocê aceitou o teleporte de " + requesterName + ".")
		return true
	default:
		return false
	}
}
