package main

import (
	"archive/zip"
	"encoding/json"
	"io"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

func TestDirection(t *testing.T) {
	for _, s := range []string{"sync", "sync --from-phone", "sync --from-pc --file ./calculations-2026.ods"} {
		if _, err := syncFile(strings.Fields(s)); err != nil {
			t.Fatal(err)
		}
	}
	for _, s := range []string{"sync --from-pc", "sync --file x", "sync --from-phone --file x", "sync --from-pc --from-phone --file x", "sync --from-pc --file x --file y"} {
		if _, err := syncFile(strings.Fields(s)); err == nil {
			t.Fatal(s)
		}
	}
}

func TestRoundTrip(t *testing.T) {
	dir := t.TempDir()
	if err := save(dir, []byte(fixture)); err != nil {
		t.Fatal(err)
	}
	for _, year := range []string{"2023", "2024"} {
		file := filepath.Join(dir, "calculations-"+year+".ods")
		payload, err := readImport(file)
		if err != nil {
			t.Fatal(err)
		}
		var data importFile
		if err = json.Unmarshal(payload, &data); err != nil {
			t.Fatal(err)
		}
		if year == "2023" {
			if len(data.Values) != 1 || data.Values[0].Cents != 10000 {
				t.Fatal(data)
			}
		} else if len(data.Values) != 2 || data.Version != 2 || !reflect.DeepEqual(data.Values[0], dailyValue{"2024-02-29", "expense", "Кава & <чай>", -385, []int64{-215, -170}}) || data.Values[1].Cents != -25 {
			t.Fatal(data)
		}
		handler := receiver{payload: payload, token: "abc", done: make(chan error, 1)}
		for _, test := range []struct {
			method, key string
			status      int
		}{{"POST", "abc", 403}, {"GET", "bad", 403}, {"GET", "abc", 200}, {"GET", "abc", 403}} {
			req := httptest.NewRequest(test.method, "https://localhost/import", nil)
			req.Header.Set("Authorization", "Bearer "+test.key)
			w := httptest.NewRecorder()
			handler.ServeHTTP(w, req)
			if w.Code != test.status || w.Code == 200 && w.Body.String() != string(payload) {
				t.Fatal(w.Code)
			}
		}
	}
}

func TestEditedCells(t *testing.T) {
	dir := t.TempDir()
	if err := save(dir, []byte(fixture)); err != nil {
		t.Fatal(err)
	}
	raw := strings.Replace(content(t, dir), ` table:formula="of:=2.15+1.70"`, "", 1)
	path := filepath.Join(dir, "calculations-2024.ods")
	for _, amount := range []string{"0", "100.25", "1.234", "-1"} {
		f, err := os.Create(path)
		if err != nil {
			t.Fatal(err)
		}
		z := zip.NewWriter(f)
		w, _ := z.Create("content.xml")
		io.WriteString(w, strings.Replace(raw, `office:value="3.85"`, `office:value="`+amount+`"`, 1))
		if err = z.Close(); err != nil {
			t.Fatal(err)
		}
		f.Close()
		data, err := readImport(path)
		switch amount {
		case "0", "100.25":
			if err != nil {
				t.Fatal(err)
			}
			var in importFile
			if err = json.Unmarshal(data, &in); err != nil {
				t.Fatal(err)
			}
			if in.Values[0].Cents != map[string]int64{"0": 0, "100.25": -10025}[amount] {
				t.Fatal(in)
			}
		default:
			if err == nil {
				t.Fatal("invalid amount accepted")
			}
		}
	}
}

func TestOriginalLayout(t *testing.T) {
	data, err := os.ReadFile("../template.ods")
	if os.IsNotExist(err) {
		t.Skip("optional original template unavailable")
	}
	if err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(t.TempDir(), "calculations-2026.ods")
	if err = os.WriteFile(path, data, 0600); err != nil {
		t.Fatal(err)
	}
	raw, err := readImport(path)
	if err != nil {
		t.Fatal(err)
	}
	var parsed importFile
	if err = json.Unmarshal(raw, &parsed); err != nil || len(parsed.Categories) == 0 || len(parsed.Values) == 0 {
		t.Fatal("template parsing", err)
	}
}

func TestExpenseFormula(t *testing.T) {
	dir := t.TempDir()
	data := strings.NewReplacer("-215", "-30200", "-170", "-9900").Replace(fixture)
	if err := save(dir, []byte(data)); err != nil {
		t.Fatal(err)
	}
	raw := content(t, dir)
	if !strings.Contains(raw, `office:value="401.00" table:formula="of:=302+99"`) {
		t.Fatal("missing addition")
	}
	path := filepath.Join(dir, "calculations-2024.ods")
	for _, tc := range []struct {
		formula string
		want    []int64
	}{
		{"302+99", []int64{-30200, -9900}},
		{"302.25 + 99 + 99", []int64{-30225, -9900, -9900}},
		{"0.01+0.02", []int64{-1, -2}},
		{"302-99", nil}, {"SUM([.B5:.B6])", nil}, {"2+0", nil}, {"1.234+3", nil}, {"1++2", nil},
	} {
		f, err := os.Create(path)
		if err != nil {
			t.Fatal(err)
		}
		z := zip.NewWriter(f)
		w, _ := z.Create("content.xml")
		io.WriteString(w, strings.Replace(raw, "of:=302+99", "of:="+tc.formula, 1))
		if err = z.Close(); err != nil {
			t.Fatal(err)
		}
		f.Close()
		payload, err := readImport(path)
		if tc.want == nil {
			if err == nil {
				t.Fatal("accepted", tc.formula)
			}
			continue
		}
		if err != nil {
			t.Fatal(err)
		}
		var in importFile
		if err = json.Unmarshal(payload, &in); err != nil {
			t.Fatal(err)
		}
		if !reflect.DeepEqual(in.Values[0].Parts, tc.want) || in.Values[0].Cents != sum(tc.want) {
			t.Fatal(in)
		}
	}
}
