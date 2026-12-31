package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	_ "embed"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"os"
	"os/signal"
	"regexp"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
	"unicode/utf8"

	"github.com/skip2/go-qrcode"
)

//go:embed LICENSES.txt
var license string

func main() {
	if len(os.Args) == 2 && os.Args[1] == "--license" {
		fmt.Print(license)
		return
	}
	file, err := syncFile(os.Args[1:])
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	var payload []byte
	if file != "" {
		payload, err = readImport(file)
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
	}
	if err := run(payload, file); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}

func address() (net.IP, error) {
	interfaces, err := net.Interfaces()
	if err != nil {
		return nil, err
	}
	virtual := regexp.MustCompile("(?i)virtual|vethernet|vpn|docker|vmware|vbox|tun|bridge")
	var fallback net.IP
	for _, iface := range interfaces {
		if iface.Flags&net.FlagUp == 0 {
			continue
		}
		addrs, _ := iface.Addrs()
		for _, a := range addrs {
			ip, _, err := net.ParseCIDR(a.String())
			if err != nil || ip.To4() == nil || !ip.IsPrivate() {
				continue
			}
			if want := os.Getenv("TRACKER_IP"); want != "" {
				if ip.String() == want {
					return ip, nil
				}
				continue
			}
			if !virtual.MatchString(iface.Name) {
				return ip, nil
			}
			fallback = ip
		}
	}
	if fallback != nil {
		return fallback, nil
	}
	return nil, errors.New("Connect to a private IPv4 network or check TRACKER_IP")
}

func credentials(ip net.IP) (tls.Certificate, string, error) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return tls.Certificate{}, "", err
	}
	now := time.Now()
	template := &x509.Certificate{SerialNumber: big.NewInt(now.UnixNano()), NotBefore: now.Add(-time.Hour), NotAfter: now.Add(time.Hour), IPAddresses: []net.IP{ip}, KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		return tls.Certificate{}, "", err
	}
	var secret [32]byte
	if _, err = rand.Read(secret[:]); err != nil {
		return tls.Certificate{}, "", err
	}
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, base64.RawURLEncoding.EncodeToString(secret[:]), nil
}

func pairing(ip net.IP, port int, cert tls.Certificate, token string) string {
	hash := sha256.Sum256(cert.Certificate[0])
	return fmt.Sprintf("tracker1|%s|%d|%s|%s", ip, port, base64.RawURLEncoding.EncodeToString(hash[:]), token)
}

const qrStart = "\033[30;107m"
const qrEnd = "\033[0m"

func render(code string) (string, error) {
	return renderLevel(code, qrcode.Medium)
}
func renderLevel(code string, level qrcode.RecoveryLevel) (string, error) {
	qr, err := qrcode.New(code, level)
	if err != nil {
		return "", err
	}
	pixels := qr.Bitmap()
	var out strings.Builder
	for y := 0; y < len(pixels); y += 2 {
		out.WriteString(qrStart)
		for x, top := range pixels[y] {
			bottom := y+1 < len(pixels) && pixels[y+1][x]
			switch {
			case top && bottom:
				out.WriteRune('█')
			case top:
				out.WriteRune('▀')
			case bottom:
				out.WriteRune('▄')
			default:
				out.WriteByte(' ')
			}
		}
		out.WriteString(qrEnd + "\n")
	}
	return out.String(), nil
}

func qrWidth(qr string) int {
	first, _, _ := strings.Cut(qr, "\n")
	return utf8.RuneCountInString(strings.TrimSuffix(strings.TrimPrefix(first, qrStart), qrEnd))
}

// Position every row independently so the bottom row never scrolls the QR.
func screen(qr, device string, width, height int, sending bool) string {
	rows := strings.Split(strings.TrimSuffix(qr, "\n"), "\n")
	size := qrWidth(qr)
	var out strings.Builder
	out.WriteString("\033[2J\033[H")
	put := func(row, cols int, line string) {
		if row >= 1 && row <= height && cols <= width {
			fmt.Fprintf(&out, "\033[%d;%dH%s", row, 1+(width-cols)/2, line)
		}
	}
	if width < size || height < len(rows) {
		msg := fmt.Sprintf("Enlarge terminal to %dx%d", size, len(rows))
		if len(msg) > width {
			msg = fmt.Sprintf("%dx%d", size, len(rows))
		}
		put((height+1)/2, len(msg), msg)
		return out.String()
	}
	top := 1 + (height-len(rows))/2
	title := "Tracker sync | Scan within 3 min | Keep QR private"
	if sending {
		title = "Import to phone | Scan within 3 min | Private QR"
	}
	put(top-1, len(title), title)
	for i, line := range rows {
		put(top+i, size, line)
	}
	put(top+len(rows), len(device), device)
	warning := "Replaces tracker.json and calculations-YYYY.ods"
	if sending {
		warning = "PC to phone | Anyone with this QR can download"
	}
	put(top+len(rows)+1, len(warning), warning)
	return out.String()
}

type receiver struct {
	token, dir string
	payload    []byte
	used       atomic.Bool
	done       chan error
}

func (s *receiver) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Connection", "close")
	method, path := "POST", "/sync"
	if s.payload != nil {
		method, path = "GET", "/import"
	}
	if r.Method != method || r.URL.Path != path || subtle.ConstantTimeCompare([]byte(r.Header.Get("Authorization")), []byte("Bearer "+s.token)) != 1 {
		w.WriteHeader(403)
		return
	}
	if s.payload == nil && (r.ContentLength <= 0 || r.ContentLength > 32<<20) {
		w.WriteHeader(413)
		return
	}
	if !s.used.CompareAndSwap(false, true) {
		w.WriteHeader(403)
		return
	}
	if s.payload != nil {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Content-Length", strconv.Itoa(len(s.payload)))
		_, err := w.Write(s.payload)
		s.done <- err
		return
	}
	data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 32<<20))
	if err == nil {
		err = save(s.dir, data)
	}
	if err != nil {
		w.WriteHeader(500)
	} else {
		w.WriteHeader(204)
	}
	s.done <- err
}

func run(payload []byte, file string) error {
	dir, err := os.Getwd()
	if err != nil {
		return err
	}
	ip, err := address()
	if err != nil {
		return err
	}
	cert, token, err := credentials(ip)
	if err != nil {
		return err
	}
	ln, err := net.ListenTCP("tcp4", &net.TCPAddr{IP: ip})
	if err != nil {
		return err
	}
	defer ln.Close()
	code := pairing(ip, ln.Addr().(*net.TCPAddr).Port, cert, token)
	if payload != nil {
		code = strings.Replace(code, "tracker1|", "trackerI|", 1)
	}
	qr, err := render(code)
	if err != nil {
		return err
	}
	port := ln.Addr().(*net.TCPAddr).Port
	device := "Android 17 discovery unavailable"
	discovery, err := advertise(ip, port)
	if err != nil {
		fmt.Fprintln(os.Stderr, "Android 17 discovery unavailable:", err)
	} else {
		defer discovery.Shutdown()
		device = fmt.Sprintf("Android 17: select Tracker-%d", port)
	}
	handler := &receiver{payload: payload, token: token, dir: dir, done: make(chan error, 1)}
	server := http.Server{Handler: handler, ReadHeaderTimeout: 8 * time.Second, ReadTimeout: 30 * time.Second, WriteTimeout: 60 * time.Second, MaxHeaderBytes: 8192}
	defer server.Close()
	stopped := make(chan error, 1)
	go func() {
		stopped <- server.Serve(tls.NewListener(ln, &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12}))
	}()
	if payload != nil {
		fmt.Printf("Sending %q to phone. Keep this QR private.\n", file)
	} else {
		fmt.Printf("Tracker %s | Scan within 3 minutes. Keep this QR private.\nReplaces tracker.json and calculations-YYYY.ods in %s\n", ip, dir)
	}
	interrupt, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()
	err = waitForSync(interrupt, code, qr, device, handler, stopped)
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	server.Shutdown(ctx)
	if payload != nil {
		fmt.Println("Data sent. Review and confirm changes on the phone.")
	} else {
		fmt.Println("Reports and tracker.json saved.")
	}
	return nil
}

func waitForSync(ctx context.Context, code, qr, device string, handler *receiver, stopped <-chan error) error {
	w, h := terminalSize()
	var resize <-chan time.Time
	var draw func() string
	if w > 0 && h > 0 && os.Getenv("TERM") != "dumb" {
		compact, err := renderLevel(code, qrcode.Low)
		if err != nil {
			return err
		}
		draw = func() string {
			if h < strings.Count(qr, "\n") || w < qrWidth(qr) {
				return screen(compact, device, w, h, handler.payload != nil)
			}
			return screen(qr, device, w, h, handler.payload != nil)
		}
		fmt.Print("\033[?1049h\033[?25l", draw())
		defer fmt.Print("\033[0m\033[?25h\033[?1049l")
		tick := time.NewTicker(250 * time.Millisecond)
		defer tick.Stop()
		resize = tick.C
	} else {
		fmt.Println(device)
		fmt.Print(qr)
	}
	expiry := time.After(3 * time.Minute)
	for {
		select {
		case <-resize:
			nw, nh := terminalSize()
			if nw > 0 && nh > 0 && (nw != w || nh != h) {
				w, h = nw, nh
				fmt.Print(draw())
			}
		case <-ctx.Done():
			if handler.used.CompareAndSwap(false, true) {
				return errors.New("Sync cancelled")
			}
			return <-handler.done
		case err := <-handler.done:
			return err
		case err := <-stopped:
			return err
		case <-expiry:
			if handler.used.CompareAndSwap(false, true) {
				return errors.New("QR expired. Run tracker sync again")
			}
			return <-handler.done
		}
	}
}
