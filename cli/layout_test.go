package main

import (
	"archive/zip"
	"encoding/xml"
	"io"

	"path/filepath"
	"strings"
	"testing"
)

func TestTemplateLayout(t *testing.T) {
	dir := t.TempDir()
	data := strings.Replace(fixture, `"months":[`, `"months":[{"date":"2024-03","categories":["a"]},{"date":"2024-04","categories":[]},`, 1)
	data = strings.Replace(data, `"entries":[`, `"entries":[{"id":"5","date":"2024-03-31","kind":"expense","category":"a","cents":-101},`, 1)
	if err := save(dir, []byte(data)); err != nil {
		t.Fatal(err)
	}
	z, err := zip.OpenReader(filepath.Join(dir, "calculations-2024.ods"))
	if err != nil {
		t.Fatal(err)
	}
	defer z.Close()
	parts := map[string]string{}
	for _, f := range z.File {
		if !strings.HasSuffix(f.Name, ".xml") {
			continue
		}
		r, err := f.Open()
		if err != nil {
			t.Fatal(err)
		}
		b, err := io.ReadAll(r)
		r.Close()
		if err != nil {
			t.Fatal(err)
		}
		if err = xml.Unmarshal(b, new(any)); err != nil {
			t.Fatal(f.Name, err)
		}
		parts[f.Name] = string(b)
	}
	for path, checks := range map[string][]string{
		"content.xml":           {`table:name="February"`, `style:column-width="2.0555in"`, `fo:font-size="14pt"`, ">Current balance<", "[.AD13]", "SUM([.B6:.AD6])", "SUM([.B5:.AF5])", "[.AF12]", "[.AC13]-", "February.A16:February.A17", "March.B15:March.B15", "94.89"},
		"Chart1/content.xml":    {"February.A16:February.B17", "Кава &amp; &lt;чай&gt;", "3.85"},
		"Chart2/content.xml":    {"March.A15:March.B15", "1.01"},
		"META-INF/manifest.xml": {"Chart1/content.xml", "Chart2/styles.xml", "application/vnd.oasis.opendocument.chart"},
		"styles.xml":            {"Excel_20_Built-in_20_Normal"},
	} {
		for _, check := range checks {
			if !strings.Contains(parts[path], check) {
				t.Errorf("%s missing %q", path, check)
			}
		}
	}
	if strings.Contains(parts["content.xml"], "Chart3") || strings.Contains(parts["Chart1/content.xml"], "{{") {
		t.Fatal("unexpected chart content")
	}
}
