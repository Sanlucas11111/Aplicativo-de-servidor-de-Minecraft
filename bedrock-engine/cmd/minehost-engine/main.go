package main

import (
	"context"
	"flag"
	"fmt"
	"os"

	"minehost/bedrock-engine/internal/lobby"
	"minehost/bedrock-engine/internal/mcserver"
	"minehost/bedrock-engine/internal/netdns"
	"minehost/bedrock-engine/internal/proxy"
)

func main() {
	netdns.ConfigureAndroidDNS()

	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "usage: minehost-engine <proxy|lobby|server> --config <path>")
		os.Exit(2)
	}

	mode := os.Args[1]
	fs := flag.NewFlagSet(mode, flag.ExitOnError)
	cfgPath := fs.String("config", "", "path to JSON config file")
	_ = fs.Parse(os.Args[2:])

	if *cfgPath == "" {
		fmt.Fprintln(os.Stderr, "missing --config <path>")
		os.Exit(2)
	}

	ctx := context.Background()
	var err error
	switch mode {
	case "proxy":
		err = proxy.Run(ctx, *cfgPath)
	case "lobby":
		err = lobby.Run(ctx, *cfgPath)
	case "server":
		err = mcserver.Run(ctx, *cfgPath)
	default:
		fmt.Fprintf(os.Stderr, "unknown mode: %s\n", mode)
		os.Exit(2)
	}

	if err != nil {
		fmt.Fprintf(os.Stderr, "[MINEHOST_FATAL] %v\n", err)
		os.Exit(1)
	}
}
