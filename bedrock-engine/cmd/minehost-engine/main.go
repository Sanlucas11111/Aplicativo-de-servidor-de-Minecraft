package main

import (
	"context"
	"flag"
	"fmt"
	"os"

	"minehost/bedrock-engine/internal/lobby"
	"minehost/bedrock-engine/internal/mcserver"
	"minehost/bedrock-engine/internal/memtune"
	"minehost/bedrock-engine/internal/netdns"
	"minehost/bedrock-engine/internal/pcpanel"
	"minehost/bedrock-engine/internal/proxy"
	"minehost/bedrock-engine/internal/standby"
)

func main() {
	memtune.ConfigurePosixSignals()
	netdns.ConfigureAndroidDNS()

	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "usage: minehost-engine <proxy|lobby|standby|server|init-world|panel> [flags]")
		os.Exit(2)
	}

	mode := os.Args[1]
	ctx := context.Background()

	if mode == "standby" {
		fs := flag.NewFlagSet("standby", flag.ExitOnError)
		lobbyCfg := fs.String("lobby-config", "", "path to lobby JSON config file")
		proxyCfg := fs.String("proxy-config", "", "path to proxy JSON config file")
		_ = fs.Parse(os.Args[2:])
		if *lobbyCfg == "" || *proxyCfg == "" {
			fmt.Fprintln(os.Stderr, "missing --lobby-config or --proxy-config")
			os.Exit(2)
		}
		if err := standby.Run(ctx, *lobbyCfg, *proxyCfg); err != nil {
			fmt.Fprintf(os.Stderr, "[MINEHOST_FATAL] %v\n", err)
			os.Exit(1)
		}
		return
	}

	if mode == "panel" {
		fs := flag.NewFlagSet("panel", flag.ExitOnError)
		dataDir := fs.String("data-dir", "./pc-data", "directory for worlds, configs and backups")
		addr := fs.String("addr", "127.0.0.1:8088", "HTTP listen address for web control panel")
		openBrowser := fs.Bool("open-browser", false, "open browser automatically on desktop")
		appMode := fs.Bool("app-mode", true, "open as standalone desktop app window when supported")
		_ = fs.Parse(os.Args[2:])
		if err := pcpanel.Run(ctx, pcpanel.Options{
			DataDir:     *dataDir,
			Addr:        *addr,
			OpenBrowser: *openBrowser,
			AppMode:     *appMode,
		}); err != nil {
			fmt.Fprintf(os.Stderr, "[MINEHOST_FATAL] %v\n", err)
			os.Exit(1)
		}
		return
	}

	fs := flag.NewFlagSet(mode, flag.ExitOnError)
	cfgPath := fs.String("config", "", "path to JSON config file")
	_ = fs.Parse(os.Args[2:])

	if *cfgPath == "" {
		fmt.Fprintln(os.Stderr, "missing --config <path>")
		os.Exit(2)
	}

	var err error
	switch mode {
	case "proxy":
		err = proxy.Run(ctx, *cfgPath)
	case "lobby":
		err = lobby.Run(ctx, *cfgPath)
	case "server":
		err = mcserver.Run(ctx, *cfgPath)
	case "init-world":
		err = mcserver.InitWorld(*cfgPath)
	default:
		fmt.Fprintf(os.Stderr, "unknown mode: %s\n", mode)
		os.Exit(2)
	}

	if err != nil {
		fmt.Fprintf(os.Stderr, "[MINEHOST_FATAL] %v\n", err)
		os.Exit(1)
	}
}
