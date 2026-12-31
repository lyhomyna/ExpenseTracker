package main

import (
	"archive/zip"
	"crypto/tls"
	"crypto/x509"
	"encoding/xml"
	"github.com/skip2/go-qrcode"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const fixture = `{"version":1,"categories":[{"id":"a","name":"Кава & <чай>"},{"id":"b","name":"Books"}],
"months":[{"date":"2024-02","categories":["b","a"]},{"date":"2023-12","categories":[]}],
"entries":[{"id":"1","date":"2023-12-31","kind":"income","cents":10000},
{"id":"2","date":"2024-02-29","kind":"expense","category":"a","cents":-215},
{"id":"3","date":"2024-02-29","kind":"expense","category":"a","cents":-170},
{"id":"4","date":"2024-02-28","kind":"adjustment","cents":-25}]}`

func content(t *testing.T, dir string) string {
	z, err := zip.OpenReader(filepath.Join(dir, "calculations-2024.ods"))
	if err != nil {
		t.Fatal(err)
	}
	defer z.Close()
	if z.File[0].Name != "mimetype" || z.File[0].Method != zip.Store {
		t.Fatal("invalid ODS")
	}
	f, err := z.Open("content.xml")
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	b, err := io.ReadAll(f)
	if err != nil {
		t.Fatal(err)
	}
	if err = xml.Unmarshal(b, new(any)); err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func TestSync(t *testing.T) {
	dir := t.TempDir()
	ip := net.ParseIP("127.0.0.1")
	cert, token, err := credentials(ip)
	if err != nil {
		t.Fatal(err)
	}
	code := pairing(ip, 54321, cert, token)
	fields := strings.Split(code, "|")
	if len(fields) != 5 || len(fields[3]) != 43 || len(fields[4]) != 43 {
		t.Fatal("pairing format")
	}
	if _, err = render(code); err != nil {
		t.Fatal(err)
	}
	s := &receiver{token: token, dir: dir, done: make(chan error, 1)}
	server := httptest.NewUnstartedServer(s)
	server.TLS = &tls.Config{Certificates: []tls.Certificate{cert}}
	server.StartTLS()
	defer server.Close()
	roots := x509.NewCertPool()
	roots.AddCert(server.Certificate())
	client := http.Client{Transport: &http.Transport{TLSClientConfig: &tls.Config{RootCAs: roots}}}
	post := func(secret string, want int) {
		req, _ := http.NewRequest("POST", server.URL+"/sync", strings.NewReader(fixture))
		req.Header.Set("Authorization", "Bearer "+secret)
		res, err := client.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		if res.StatusCode != want {
			t.Fatal(res.Status)
		}
	}
	post("bad", 403)
	post(token, 204)
	post(token, 403)
	if err = <-s.done; err != nil {
		t.Fatal(err)
	}
	b, err := os.ReadFile(filepath.Join(dir, "tracker.json"))
	if err != nil || string(b) != fixture {
		t.Fatal("backup")
	}
	text := content(t, dir)
	for _, v := range []string{"Кава &amp; &lt;чай&gt;", "SUM([.B6:.AD6])", "95.90", "3.85"} {
		if !strings.Contains(text, v) {
			t.Fatal(v)
		}
	}
	edit := strings.Replace(fixture, "-215", "-115", 1)
	if err = save(dir, []byte(edit)); err != nil || !strings.Contains(content(t, dir), "96.90") {
		t.Fatal("update", err)
	}
}

func TestRollback(t *testing.T) {
	dir := t.TempDir()
	if err := save(dir, []byte(strings.Replace(fixture, "2024-02-29", "2024-02-30", 1))); err == nil {
		t.Fatal("invalid date")
	}
	if err := os.Mkdir(filepath.Join(dir, "tracker.json"), 0700); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "calculations-2023.ods")
	if err := os.WriteFile(path, []byte("original"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := save(dir, []byte(fixture)); err == nil {
		t.Fatal("conflict")
	}
	if b, _ := os.ReadFile(path); string(b) != "original" {
		t.Fatal("not restored")
	}
	if _, err := os.Stat(filepath.Join(dir, "calculations-2024.ods")); !os.IsNotExist(err) {
		t.Fatal("not rolled back")
	}
}

func TestCenteredQR(t *testing.T) {
	code := "tracker1|192.168.100.100|55555|" + strings.Repeat("a", 43) + "|" + strings.Repeat("b", 43)
	qr, err := render(code)
	if err != nil {
		t.Fatal(err)
	}
	for _, test := range []struct {
		width, height int
		first, last   string
	}{
		{120, 41, "\033[8;34H", "\033[34;34H"},
		{80, 30, "\033[2;14H", "\033[28;14H"},
		{53, 27, "\033[1;1H", "\033[27;1H"},
	} {
		output := screen(qr, "Tracker", test.width, test.height, false)
		if !strings.Contains(output, test.first+qrStart) || !strings.Contains(output, test.last+qrStart) || strings.Count(output, qrStart) != 27 {
			t.Fatalf("misaligned at %dx%d", test.width, test.height)
		}
	}
	if strings.Contains(screen(qr, "Tracker", 48, 20, false), qrStart) {
		t.Fatal("cropped QR")
	}
	compact, err := renderLevel(code, qrcode.Low)
	if err != nil || !strings.Contains(screen(compact, "Tracker", 80, 25, false), "\033[1;16H"+qrStart) {
		t.Fatal("compact layout", err)
	}
}
