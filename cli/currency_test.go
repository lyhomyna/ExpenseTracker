package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestCurrencyIsolation(t *testing.T) {
	dir := t.TempDir()
	for _, currency := range []string{"UAH", "EUR", "USD"} {
		data := strings.Replace(fixture, `"version":1`, `"version":2,"currency":"`+currency+`"`, 1)
		err := save(dir, []byte(data))
		if currency == "USD" {
			if err == nil {
				t.Fatal("accepted USD")
			}
			continue
		}
		if err != nil {
			t.Fatal(err)
		}
	}
	for _, currency := range []string{"EUR", "UAH"} {
		name := "calculations-2024-" + currency + ".ods"
		raw, err := readImport(filepath.Join(dir, name))
		if err != nil {
			t.Fatal(err)
		}
		var file importFile
		if json.Unmarshal(raw, &file) != nil || file.File != name || file.Values[0].Cents != -385 {
			t.Fatal("roundtrip", currency)
		}
		data, err := os.ReadFile(filepath.Join(dir, "tracker-"+currency+".json"))
		if err != nil || !strings.Contains(string(data), currency) {
			t.Fatal("backup", currency)
		}
	}
	if err := os.Rename(filepath.Join(dir, "calculations-2024-EUR.ods"), filepath.Join(dir, "calculations-2024.ods")); err != nil {
		t.Fatal(err)
	}
	if _, err := readImport(filepath.Join(dir, "calculations-2024.ods")); err == nil {
		t.Fatal("accepted renamed EUR workbook")
	}
}
