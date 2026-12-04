// Command vortex is the Vortex VPN client, server and key tool.
package main

import (
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"os"
	"strings"

	"github.com/noname0101-main/Claude-Code/vortex/internal/core"
)

// version is set at build time (-ldflags "-X main.version=...").
var version = "dev"

const usageText = `Vortex: a small, fast, encrypted L3 tunnel.

Usage:
  vortex genkey [-o FILE]          generate a private key (base64)
  vortex pubkey < KEYFILE          print the public key of a private key
  vortex genconfig -endpoint HOST  generate a server config and client configs
  vortex up [-c FILE]              connect (client, foreground)
  vortex down                      disconnect a running client
  vortex status [-json]            show tunnel status
  vortex server [-c FILE]          run the server (Linux)
  vortex cleanup [-server]         remove leftover firewall/route/DNS state
  vortex version                   print the version

Run "vortex COMMAND -h" for the options of a command.
`

func usage() { fmt.Fprint(os.Stderr, usageText) }

// errUsage marks errors already explained by flag output.
var errUsage = errors.New("usage")

func main() {
	if len(os.Args) < 2 {
		usage()
		os.Exit(2)
	}
	cmd, args := os.Args[1], os.Args[2:]
	var err error
	switch cmd {
	case "genkey":
		err = cmdGenkey(args)
	case "pubkey":
		err = cmdPubkey(args)
	case "genconfig":
		err = cmdGenconfig(args)
	case "up":
		err = cmdUp(args)
	case "down":
		err = cmdDown(args)
	case "status":
		err = cmdStatus(args)
	case "server":
		err = cmdServer(args)
	case workerCmd:
		err = cmdServerWorker(args)
	case "cleanup":
		err = cmdCleanup(args)
	case "version", "-version", "--version":
		fmt.Println("vortex", version)
	case "help", "-h", "-help", "--help":
		usage()
	default:
		fmt.Fprintf(os.Stderr, "vortex: unknown command %q\n\n", cmd)
		usage()
		os.Exit(2)
	}
	if err != nil {
		if !errors.Is(err, errUsage) {
			fmt.Fprintln(os.Stderr, "vortex:", err)
		}
		os.Exit(1)
	}
}

func newFlagSet(name, synopsis string) *flag.FlagSet {
	fs := flag.NewFlagSet(name, flag.ContinueOnError)
	fs.Usage = func() {
		fmt.Fprintf(fs.Output(), "Usage: vortex %s %s\n\nOptions:\n", name, synopsis)
		fs.PrintDefaults()
	}
	return fs
}

func parseFlags(fs *flag.FlagSet, args []string) error {
	if err := fs.Parse(args); err != nil {
		if errors.Is(err, flag.ErrHelp) {
			os.Exit(0)
		}
		return errUsage
	}
	return nil
}

// newLogger returns a text logger on stderr. Keys and packet contents are
// never logged anywhere in Vortex; public keys appear only shortened.
func newLogger(level string) *slog.Logger {
	var lv slog.Level
	switch strings.ToLower(level) {
	case "debug":
		lv = slog.LevelDebug
	case "warn":
		lv = slog.LevelWarn
	case "error":
		lv = slog.LevelError
	default:
		lv = slog.LevelInfo
	}
	return slog.New(slog.NewTextHandler(os.Stderr, &slog.HandlerOptions{Level: lv}))
}

// ---------------------------------------------------------------- keys

func cmdGenkey(args []string) error {
	fs := newFlagSet("genkey", "[-o FILE]")
	out := fs.String("o", "", "write the key to FILE (created with mode 0600) instead of stdout")
	if err := parseFlags(fs, args); err != nil {
		return err
	}
	k, err := core.GeneratePrivateKey()
	if err != nil {
		return err
	}
	defer k.Zero()
	line := k.String() + "\n"
	if *out == "" {
		_, err = io.WriteString(os.Stdout, line)
		return err
	}
	return writeSecretFile(*out, []byte(line))
}

func cmdPubkey(args []string) error {
	fs := newFlagSet("pubkey", "< PRIVATE_KEY_FILE")
	if err := parseFlags(fs, args); err != nil {
		return err
	}
	buf := make([]byte, 1024)
	n, err := io.ReadFull(os.Stdin, buf)
	if err != nil && !errors.Is(err, io.ErrUnexpectedEOF) && !errors.Is(err, io.EOF) {
		return err
	}
	k, err := core.ParsePrivateKey(strings.TrimSpace(string(buf[:n])))
	clear(buf)
	if err != nil {
		return errors.New("stdin does not contain a valid private key")
	}
	defer k.Zero()
	fmt.Println(k.PublicKey().String())
	return nil
}

// writeSecretFile creates path with mode 0600, refusing to overwrite.
func writeSecretFile(path string, data []byte) error {
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	if err := restrictFile(f); err != nil {
		f.Close()
		os.Remove(path)
		return err
	}
	if _, err := f.Write(data); err != nil {
		f.Close()
		return err
	}
	return f.Close()
}
