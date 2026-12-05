//go:build windows

package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"os"
	"path/filepath"
	"time"

	"github.com/Microsoft/go-winio"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

const (
	serviceName        = "NoverService"
	serviceDisplay     = "NOVER VPN Service"
	serviceDescription = "Runs NOVER VPN connections for the NOVER app."
	defaultInterface   = "NOVER"
	platform           = "windows"
	// SYSTEM and Administrators: full control. Interactive users: read and
	// write (the app runs as the signed-in user). Network logons are not
	// interactive, and winio rejects remote clients.
	pipeSDDL = "D:P(A;;GA;;;SY)(A;;GA;;;BA)(A;;GRGW;;;IU)"
)

func programData() string {
	if pd := os.Getenv("ProgramData"); pd != "" {
		return pd
	}
	return `C:\ProgramData`
}

func dataDir() string { return filepath.Join(programData(), "NOVER") }

func defaultStatePath() string { return filepath.Join(dataDir(), "state.json") }
func defaultSocket() string    { return `\\.\pipe\nover-daemon` }

func requireAdmin() error {
	if !windows.GetCurrentProcessToken().IsElevated() {
		return errors.New("this command needs Administrator rights (run from an elevated prompt)")
	}
	return nil
}

// listen creates the named pipe. If the name is already taken, the service
// refuses to start: another process could be posing as noverd.
func listen(path string, log *slog.Logger) (net.Listener, error) {
	timeout := 500 * time.Millisecond
	if c, err := winio.DialPipe(path, &timeout); err == nil {
		c.Close()
		return nil, errors.New("the NOVER pipe is already in use by another process")
	}
	return winio.ListenPipe(path, &winio.PipeConfig{SecurityDescriptor: pipeSDDL,
		InputBufferSize: 64 << 10, OutputBufferSize: 64 << 10})
}

func isService() bool {
	ok, err := svc.IsWindowsService()
	return err == nil && ok
}

// openLog opens the service log in %ProgramData%\NOVER (SYSTEM and
// Administrators only). It is restarted when it grows beyond 4 MiB.
func openLog() (io.WriteCloser, error) {
	if err := secureDir(dataDir()); err != nil {
		return nil, err
	}
	p := filepath.Join(dataDir(), "noverd.log")
	if fi, err := os.Stat(p); err == nil && fi.Size() > 4<<20 {
		_ = os.Rename(p, p+".old")
	}
	return os.OpenFile(p, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
}

func secureDir(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	sd, err := windows.SecurityDescriptorFromString("D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)")
	if err != nil {
		return err
	}
	dacl, _, err := sd.DACL()
	if err != nil {
		return err
	}
	return windows.SetNamedSecurityInfo(dir, windows.SE_FILE_OBJECT,
		windows.DACL_SECURITY_INFORMATION|windows.PROTECTED_DACL_SECURITY_INFORMATION, nil, nil, dacl, nil)
}

type service struct{ log *slog.Logger }

func (s *service) Execute(_ []string, req <-chan svc.ChangeRequest, status chan<- svc.Status) (bool, uint32) {
	status <- svc.Status{State: svc.StartPending}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	done := make(chan error, 1)
	go func() {
		done <- serve(ctx, runOptions{state: defaultStatePath(), socket: defaultSocket(), level: "info"}, s.log)
	}()
	status <- svc.Status{State: svc.Running, Accepts: svc.AcceptStop | svc.AcceptShutdown}
	for {
		select {
		case c := <-req:
			switch c.Cmd {
			case svc.Interrogate:
				status <- c.CurrentStatus
			case svc.Stop, svc.Shutdown:
				status <- svc.Status{State: svc.StopPending, WaitHint: 15000}
				cancel()
				<-done
				return false, 0
			}
		case err := <-done:
			if err != nil {
				s.log.Error("service failed", "err", err)
				return true, 1
			}
			return false, 0
		}
	}
}

func runService() error {
	w, err := openLog()
	if err != nil {
		w = nopCloser{io.Discard}
	}
	defer w.Close()
	return svc.Run(serviceName, &service{log: newLogger(w, "info")})
}

type nopCloser struct{ io.Writer }

func (nopCloser) Close() error { return nil }

// installService registers NoverService for this noverd.exe and starts it.
// If the service exists (an upgrade, or the program moved), it is stopped and
// its configuration is replaced, keeping noverd's state.
func installService() error {
	if err := requireAdmin(); err != nil {
		return err
	}
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()

	s, err := m.OpenService(serviceName)
	if err == nil {
		defer s.Close()
		if err := stopService(s); err != nil {
			return err
		}
		cfg, err := s.Config()
		if err != nil {
			return err
		}
		// Quoted: an unquoted path with spaces lets Windows try
		// "C:\Program.exe" first.
		cfg.BinaryPathName = windows.EscapeArg(exe)
		cfg.ServiceType = windows.SERVICE_WIN32_OWN_PROCESS
		cfg.StartType = mgr.StartAutomatic
		cfg.ErrorControl = mgr.ErrorNormal
		cfg.ServiceStartName = "LocalSystem"
		cfg.DisplayName = serviceDisplay
		cfg.Description = serviceDescription
		if err := s.UpdateConfig(cfg); err != nil {
			return fmt.Errorf("update %s: %w", serviceName, err)
		}
	} else {
		// CreateService quotes the path itself.
		s, err = m.CreateService(serviceName, exe, mgr.Config{
			DisplayName:  serviceDisplay,
			Description:  serviceDescription,
			StartType:    mgr.StartAutomatic,
			ServiceType:  windows.SERVICE_WIN32_OWN_PROCESS,
			ErrorControl: mgr.ErrorNormal,
		})
		if err != nil {
			return err
		}
		defer s.Close()
	}
	_ = s.SetRecoveryActions([]mgr.RecoveryAction{
		{Type: mgr.ServiceRestart, Delay: 3 * time.Second},
		{Type: mgr.ServiceRestart, Delay: 10 * time.Second},
		{Type: mgr.ServiceRestart, Delay: 30 * time.Second},
	}, 24*60*60)
	if err := s.Start(); err != nil {
		return fmt.Errorf("installed, but the service did not start: %w", err)
	}
	fmt.Println("NOVER service installed and started.")
	return nil
}

// stopServiceCommand stops NoverService if it is installed, so that its
// files can be replaced. Not being installed is not an error.
func stopServiceCommand() error {
	if err := requireAdmin(); err != nil {
		return err
	}
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()
	s, err := m.OpenService(serviceName)
	if err != nil {
		fmt.Printf("%s is not installed.\n", serviceName)
		return nil
	}
	defer s.Close()
	if err := stopService(s); err != nil {
		return err
	}
	fmt.Println("NOVER service stopped.")
	return nil
}

// stopService asks the service to stop and waits up to 30 seconds for it.
func stopService(s *mgr.Service) error {
	st, err := s.Query()
	if err != nil {
		return err
	}
	if st.State == svc.Stopped {
		return nil
	}
	if st.State != svc.StopPending {
		if st, err = s.Control(svc.Stop); err != nil {
			return fmt.Errorf("stop %s: %w", serviceName, err)
		}
	}
	for deadline := time.Now().Add(30 * time.Second); st.State != svc.Stopped; {
		if time.Now().After(deadline) {
			return fmt.Errorf("%s did not stop within 30 seconds", serviceName)
		}
		time.Sleep(500 * time.Millisecond)
		if st, err = s.Query(); err != nil {
			return err
		}
	}
	return nil
}

func uninstallService() error {
	if err := requireAdmin(); err != nil {
		return err
	}
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()
	s, err := m.OpenService(serviceName)
	if err != nil {
		return fmt.Errorf("%s is not installed", serviceName)
	}
	defer s.Close()
	if err := stopService(s); err != nil {
		return err
	}
	if err := s.Delete(); err != nil {
		return err
	}
	fmt.Println("NOVER service removed.")
	return nil
}
