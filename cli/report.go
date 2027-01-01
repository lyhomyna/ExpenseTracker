package main

import (
	"archive/zip"
	"bytes"
	_ "embed"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"

	"strings"
	"time"
)

//go:embed header.xml
var header string

//go:embed manifest.xml
var manifest string

type category struct{ ID, Name string }
type entry struct {
	ID, Date, Kind, Category string
	Cents                    int64
}
type month struct {
	Date           string
	Categories     []string
	days           int
	amounts        map[string][]int64
	parts          map[string]map[int][]int64
	income, adjust []int64
}
type snapshot struct {
	Currency   string
	Version    int
	Categories []category
	Months     []month
	Entries    []entry
}

var invalid = errors.New("invalid Tracker snapshot")

func (s *snapshot) prepare() (map[string]string, error) {
	legacy := s.Version == 1 && s.Currency == ""
	current := s.Version == 2 && (s.Currency == "UAH" || s.Currency == "EUR")
	if (!legacy && !current) || len(s.Months) == 0 || len(s.Months) > 1200 || s.Entries == nil || s.Categories == nil {
		return nil, invalid
	}
	names := map[string]string{}
	for _, c := range s.Categories {
		if c.ID == "" || c.Name == "" || names[c.ID] != "" {
			return nil, invalid
		}
		names[c.ID] = c.Name
	}
	sort.Slice(s.Months, func(i, j int) bool { return s.Months[i].Date < s.Months[j].Date })
	months := map[string]*month{}
	count := 0
	for i := range s.Months {
		m := &s.Months[i]
		date, err := time.Parse("2006-01", m.Date)
		count += len(m.Categories)
		if err != nil || months[m.Date] != nil || m.Categories == nil || count > 100000 {
			return nil, invalid
		}
		months[m.Date] = m
		m.days = date.AddDate(0, 1, -1).Day()
		m.income = make([]int64, m.days)
		m.adjust = make([]int64, m.days)
		m.amounts = map[string][]int64{}
		m.parts = map[string]map[int][]int64{}
		for _, id := range m.Categories {
			if names[id] == "" || m.amounts[id] != nil {
				return nil, invalid
			}
			m.amounts[id] = make([]int64, m.days)
		}
	}
	ids := map[string]bool{}
	remaining := int64(1<<53 - 1)
	for _, e := range s.Entries {
		d, err := time.Parse(time.DateOnly, e.Date)
		m := months[d.Format("2006-01")]
		if err != nil || m == nil || e.ID == "" || ids[e.ID] || e.Cents > remaining || e.Cents < -remaining {
			return nil, invalid
		}
		ids[e.ID] = true
		if e.Cents < 0 {
			remaining += e.Cents
		} else {
			remaining -= e.Cents
		}
		i := d.Day() - 1
		switch {
		case e.Kind == "income" && e.Cents > 0:
			m.income[i] += e.Cents
		case e.Kind == "expense" && e.Cents < 0 && m.amounts[e.Category] != nil:
			m.amounts[e.Category][i] -= e.Cents
			if m.parts[e.Category] == nil {
				m.parts[e.Category] = make(map[int][]int64)
			}
			m.parts[e.Category][i] = append(m.parts[e.Category][i], -e.Cents)
		case e.Kind == "adjustment":
			m.adjust[i] += e.Cents
		default:
			return nil, invalid
		}
	}
	return names, nil
}

func col(i int) string {
	if i >= 26 {
		return "A" + string(rune('A'+i-26))
	}
	return string(rune('A' + i))
}
func money(n int64) string {
	if n < 0 {
		return "-" + money(-n)
	}
	return fmt.Sprintf("%d.%02d", n/100, n%100)
}

type sheet struct{ strings.Builder }

func (b *sheet) begin() { b.WriteString(`<table:table-row table:style-name="ro1">`) }
func (b *sheet) end()   { b.WriteString(`</table:table-row>`) }
func (b *sheet) cell(value, style, kind, attrs string) {
	if style != "" {
		attrs += ` table:style-name="` + style + `"`
	}
	fmt.Fprintf(b, `<table:table-cell office:value-type="%s"%s><text:p>`, kind, attrs)
	xml.EscapeText(b, []byte(value))
	b.WriteString(`</text:p></table:table-cell>`)
}
func (b *sheet) label(v, style string) { b.cell(v, style, "string", "") }
func (b *sheet) number(v int64, style, formula string) {
	value := money(v)
	attrs := ` office:value="` + value + `"`
	if formula != "" {
		attrs += ` table:formula="of:=` + formula + `"`
	}
	b.cell(value, style, "float", attrs)
}

func ods(book *workbook) ([]byte, error) {
	var buf bytes.Buffer
	z := zip.NewWriter(&buf)
	type part struct {
		name, data string
		method     uint16
	}
	parts := []part{
		{"mimetype", "application/vnd.oasis.opendocument.spreadsheet", zip.Store},
		{"content.xml", book.String(), zip.Deflate},
		{"styles.xml", styles, zip.Deflate},
	}
	var entries strings.Builder
	for i, chart := range book.charts {
		path := fmt.Sprintf("Chart%d/", i+1)
		fmt.Fprintf(&entries, `<manifest:file-entry manifest:full-path="%s" manifest:media-type="application/vnd.oasis.opendocument.chart"/>`, path)
		parts = append(parts, part{path + "content.xml", chart, zip.Deflate}, part{path + "styles.xml", chartStyles, zip.Deflate})
	}
	for _, item := range parts[2:] {
		fmt.Fprintf(&entries, `<manifest:file-entry manifest:full-path="%s" manifest:media-type="text/xml"/>`, item.name)
	}
	index := strings.Replace(manifest, "</manifest:manifest>", entries.String()+"</manifest:manifest>", 1)
	parts = append(parts, part{"META-INF/manifest.xml", index, zip.Deflate})
	for _, item := range parts {
		w, err := z.CreateHeader(&zip.FileHeader{Name: item.name, Method: item.method})
		if err != nil {
			return nil, err
		}
		if _, err = w.Write([]byte(item.data)); err != nil {
			return nil, err
		}
	}
	if err := z.Close(); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}

func save(dir string, data []byte) error {
	var s snapshot
	if err := json.Unmarshal(data, &s); err != nil {
		return invalid
	}
	names, err := s.prepare()
	if err != nil {
		return err
	}
	stage, err := os.MkdirTemp(dir, ".tracker-")
	if err != nil {
		return err
	}
	cleanup := true
	defer func() {
		if cleanup {
			os.RemoveAll(stage)
		}
	}()
	var files []string
	suffix := ""
	if s.Currency != "" {
		suffix = "-" + s.Currency
	}
	var balance int64
	for len(s.Months) > 0 {
		year := s.Months[0].Date[:4]
		var b workbook
		b.currency = s.Currency
		b.WriteString(header)
		for len(s.Months) > 0 && s.Months[0].Date[:4] == year {
			balance = s.Months[0].write(&b, names, balance)
			s.Months = s.Months[1:]
		}
		b.WriteString("</office:spreadsheet></office:body></office:document-content>")
		raw, err := ods(&b)
		if err != nil {
			return err
		}
		name := "calculations-" + year + suffix + ".ods"
		if err = os.WriteFile(filepath.Join(stage, name), raw, 0600); err != nil {
			return err
		}
		files = append(files, name)
	}
	backupName := "tracker" + suffix + ".json"
	if err = os.WriteFile(filepath.Join(stage, backupName), data, 0600); err != nil {
		return err
	}
	files = append(files, backupName)
	// Back up existing files until every replacement has succeeded.
	type change struct{ path, backup string }
	var changes []change
	rollback := func(cause error) error {
		for _, c := range changes {
			var e error
			if c.backup != "" {
				e = os.Rename(c.backup, c.path)
			} else {
				e = os.Remove(c.path)
			}
			if e != nil && !os.IsNotExist(e) {
				cleanup = false
				cause = errors.Join(cause, e)
			}
		}
		return cause
	}
	for _, name := range files {
		target := filepath.Join(dir, name)
		backup := ""
		if info, e := os.Lstat(target); e == nil {
			if !info.Mode().IsRegular() {
				return rollback(fmt.Errorf("expected a file at %s", target))
			}
			backup = filepath.Join(stage, name+".old")
			if err = os.Rename(target, backup); err != nil {
				return rollback(err)
			}
		} else if !os.IsNotExist(e) {
			return rollback(e)
		}
		changes = append(changes, change{target, backup})
		if err = os.Rename(filepath.Join(stage, name), target); err != nil {
			return rollback(err)
		}
	}
	return nil
}
