// Command noverd is the NOVER client service. It signs in to the NOVER
// API, keeps this computer's device key, brings the tunnel up, verifies it
// and runs the kill switch. The desktop app is an unprivileged view that
// controls it over a local channel (docs/IPC.md).
//
//	noverd run        run in the foreground (systemd, or for debugging)
//	noverd install    install (or update) and start the Windows service
//	noverd stop       stop the Windows service, e.g. before replacing its files
//	noverd uninstall  stop and remove the Windows service
//	noverd cleanup    remove network changes left by a killed service
//	noverd version    print the version
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"os"
	"os/signal"
	"strings"
	"syscall"

	"github.com/noname0101-main/Claude-Code/nover/internal/config"
	"github.com/noname0101-main/Claude-Code/nover/internal/daemon"
	"github.com/noname0101-main/Claude-Code/nover/internal/netcfg"
)

// Set at build time:
//
//	-ldflags "-X main.version=1.0.0 -X main.apiBase=https://api.example.com"
//
// A build without apiBase is a development build: the app shows that it is
// in development mode and may point it at a local API.
var (
	version = "dev"
	apiBase = ""
)

const usageText = `noverd: the NOVER VPN client service.

Usage:
  noverd run [-state FILE] [-socket PATH] [-log-level LEVEL] [-api URL]
  noverd install      install (or update) and start the Windows service
  noverd stop         stop the Windows service, e.g. before replacing its files
  noverd uninstall    stop and remove the Windows service
  noverd cleanup      remove routes/firewall/DNS left by a killed service
  noverd version
`

type runOptions struct {
	state, socket, level, api string
}

func main() {
	if isService() {
		if err := runService(); err != nil {
			os.Exit(1)
		}
		return
	}
	cmd, args := "help", []string(nil)
	if len(os.Args) > 1 {
		cmd, args = os.Args[1], os.Args[2:]
	}
	var err error
	switch cmd {
	case "run":
		var o runOptions
		if o, err = parseRun(args); err == nil {
			err = runForeground(o)
		}
	case "install":
		err = installService()
	case "stop":
		err = stopServiceCommand()
	case "uninstall":
		err = uninstallService()
	case "cleanup":
		if err = requireAdmin(); err == nil {
			err = netcfg.CleanupClient(config.DefaultTable, newLogger(os.Stderr, "info"))
		}
	case "version":
		fmt.Println("noverd", version)
	case "help", "-h", "--help":
		fmt.Print(usageText)
	default:
		fmt.Fprint(os.Stderr, usageText)
		os.Exit(2)
	}
	if err != nil {
		if !errors.Is(err, flag.ErrHelp) {
			fmt.Fprintln(os.Stderr, "noverd:", err)
		}
		os.Exit(1)
	}
}

func parseRun(args []string) (runOptions, error) {
	fs := flag.NewFlagSet("run", flag.ContinueOnError)
	o := runOptions{}
	fs.StringVar(&o.state, "state", defaultStatePath(), "state file (session, device key, settings)")
	fs.StringVar(&o.socket, "socket", defaultSocket(), "IPC socket or pipe")
	fs.StringVar(&o.level, "log-level", "info", "debug, info, warn or error")
	fs.StringVar(&o.api, "api", "", "API base URL (development builds only)")
	if err := fs.Parse(args); err != nil {
		return o, err
	}
	if fs.NArg() > 0 {
		return o, fmt.Errorf("unexpected argument %q", fs.Arg(0))
	}
	if o.api != "" && apiBase != "" {
		return o, errors.New("-api is only accepted by development builds")
	}
	return o, nil
}

func newLogger(w io.Writer, level string) *slog.Logger {
	var lv slog.Level
	switch strings.ToLower(level) {
	case "debug":
		lv = slog.LevelDebug
	case "warn":
		lv = slog.LevelWarn
	case "error":
		lv = slog.LevelError
	}
	return slog.New(slog.NewTextHandler(w, &slog.HandlerOptions{Level: lv}))
}

func runForeground(o runOptions) error {
	if err := requireAdmin(); err != nil {
		return err
	}
	log := newLogger(os.Stderr, o.level)
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	return serve(ctx, o, log)
}

// serve runs the service until ctx is cancelled.
func serve(ctx context.Context, o runOptions, log *slog.Logger) error {
	env, base := "production", apiBase
	if base == "" {
		env, base = "development", o.api
	}
	host, _ := os.Hostname()
	ln, err := listen(o.socket, log)
	if err != nil {
		return fmt.Errorf("listen on %s: %w", o.socket, err)
	}
	defer ln.Close()
	// Remove routes/firewall/DNS left behind if the service was killed
	// while connected. A held kill switch is re-engaged by Start.
	if err := netcfg.CleanupClient(config.DefaultTable, log); err != nil {
		log.Debug("cleanup", "err", err)
	}
	d, err := daemon.New(daemon.Options{
		StatePath: o.state, Version: version, DefaultAPIBase: base, Environment: env,
		Interface: defaultInterface, Platform: platform, DeviceName: host, Logger: log,
	})
	if err != nil {
		return err
	}
	log.Info("NOVER service started", "version", version, "environment", env, "socket", o.socket)
	d.Start()
	done := make(chan error, 1)
	go func() { done <- d.Serve(ln) }()
	select {
	case <-ctx.Done():
	case err = <-done:
		log.Error("IPC listener stopped", "err", err)
	}
	ln.Close()
	d.Close()
	log.Info("NOVER service stopped")
	return err
}
