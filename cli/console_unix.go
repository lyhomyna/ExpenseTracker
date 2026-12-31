//go:build unix

package main

import "golang.org/x/sys/unix"

func terminalSize() (int, int) {
	size, err := unix.IoctlGetWinsize(unix.Stdout, unix.TIOCGWINSZ)
	if err != nil {
		return 0, 0
	}
	return int(size.Col), int(size.Row)
}
