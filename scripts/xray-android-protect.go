//go:build android

package main

import (
	"context"
	"fmt"
	"net"
	"os"
	"syscall"
	"time"

	"github.com/xtls/xray-core/transport/internet"
)

func init() {
	sockPath := os.Getenv("XRAY_PROTECT_SOCK")
	if sockPath == "" {
		return
	}

	protectFd := func(fd int) error {
		conn, err := net.DialTimeout("unix", sockPath, 3*time.Second)
		if err != nil {
			return fmt.Errorf("dial protect sock: %w", err)
		}
		defer conn.Close()
		_ = conn.SetDeadline(time.Now().Add(3 * time.Second))
		uconn, ok := conn.(*net.UnixConn)
		if !ok {
			return fmt.Errorf("unexpected protect connection type")
		}
		rights := syscall.UnixRights(fd)
		if _, _, err := uconn.WriteMsgUnix([]byte{1}, rights, nil); err != nil {
			return fmt.Errorf("send protect fd: %w", err)
		}
		var ack [1]byte
		if _, err := uconn.Read(ack[:]); err != nil {
			return fmt.Errorf("read protect ack: %w", err)
		}
		if ack[0] != 0 {
			return fmt.Errorf("vpn protect rejected fd=%d (code=%d)", fd, ack[0])
		}
		return nil
	}

	controller := func(network, address string, c syscall.RawConn) error {
		host, _, err := net.SplitHostPort(address)
		if err == nil {
			if ip := net.ParseIP(host); ip != nil && ip.IsLoopback() {
				return nil
			}
		}
		var protectErr error
		if ctrlErr := c.Control(func(fd uintptr) {
			protectErr = protectFd(int(fd))
		}); ctrlErr != nil {
			return ctrlErr
		}
		return protectErr
	}

	_ = internet.RegisterDialerController(controller)

	dialer := &net.Dialer{
		Timeout: 5 * time.Second,
		Control: controller,
	}
	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
			return dialer.DialContext(ctx, network, address)
		},
	}
}
