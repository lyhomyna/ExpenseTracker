package main

import (
	"archive/zip"
	"encoding/json"
	"encoding/xml"
	"errors"

	"fmt"
	"io"
	"math"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf16"
)

var usage = errors.New("Usage: tracker sync --from-phone\n       tracker sync --from-pc --file ./calculations-YYYY.ods")

func syncFile(args []string) (string, error) {
	if len(args) == 0 || args[0] != "sync" {
		return "", usage
	}
	if len(args) == 1 {
		return "", nil
	}
	if len(args) == 2 && args[1] == "--from-phone" {
		return "", nil
	}
	if len(args) == 4 && args[1] == "--from-pc" && args[2] == "--file" && args[3] != "" {
		return args[3], nil
	}
	return "", usage
}

type sheetCategory struct {
	Month string `json:"month"`
	Name  string `json:"name"`
}
type dailyValue struct {
	Date  string  `json:"date"`
	Kind  string  `json:"kind"`
	Name  string  `json:"name"`
	Cents int64   `json:"cents"`
	Parts []int64 `json:"parts,omitempty"`
}

var expenseTerm = regexp.MustCompile(`^[0-9]{1,10}([.][0-9]{1,2})?$`)

// Only literal addition is supported. The cached spreadsheet result may be stale.
func expenseParts(formula string) ([]int64, error) {
	expr := strings.TrimSpace(formula)
	expr = strings.TrimPrefix(expr, "of:")
	expr = strings.TrimPrefix(expr, "oooc:")
	if !strings.HasPrefix(expr, "=") || len(expr) > 1<<20 {
		return nil, invalid
	}
	terms := strings.Split(expr[1:], "+")
	if len(terms) < 2 || len(terms) > 50000 {
		return nil, invalid
	}
	parts := make([]int64, len(terms))
	for i, term := range terms {
		term = strings.TrimSpace(term)
		if !expenseTerm.MatchString(term) {
			return nil, invalid
		}
		whole, frac, _ := strings.Cut(term, ".")
		cents, err := strconv.ParseInt(whole+(frac + "00")[:2], 10, 64)
		if err != nil || cents == 0 {
			return nil, invalid
		}
		parts[i] = -cents
	}
	return parts, nil
}

type importFile struct {
	Categories   []sheetCategory `json:"categories"`
	Version      int             `json:"version"`
	File         string          `json:"file"`
	Values       []dailyValue    `json:"values"`
	transactions int
}

type odsCell struct {
	Repeat  int    `xml:"number-columns-repeated,attr"`
	Type    string `xml:"value-type,attr"`
	Value   string `xml:"value,attr"`
	Formula string `xml:"formula,attr"`
	Text    string `xml:"p"`
}
type odsRow struct {
	Repeat  int        `xml:"number-rows-repeated,attr"`
	Cells   []odsCell  `xml:"table-cell"`
	Covered []struct{} `xml:"covered-table-cell"`
}

func readImport(path string) ([]byte, error) {
	name := filepath.Base(path)
	if !regexp.MustCompile(`^calculations-[0-9]{4}(-(EUR|UAH))?\.ods$`).MatchString(name) {
		return nil, errors.New("select calculations-YYYY-UAH.ods or calculations-YYYY-EUR.ods (legacy calculations-YYYY.ods is UAH)")
	}
	year, _ := strconv.Atoi(name[13:17])
	if year == 0 {
		return nil, errors.New("invalid year")
	}
	archive, err := zip.OpenReader(path)
	if err != nil {
		return nil, err
	}
	defer archive.Close()
	f, err := archive.Open("content.xml")
	if err != nil {
		return nil, err
	}
	defer f.Close()
	const limit = 64 << 20
	input := &io.LimitedReader{R: f, N: limit}
	dec := xml.NewDecoder(input)
	data := importFile{Version: 1, File: name, Values: []dailyValue{}, Categories: []sheetCategory{}}
	seen := map[time.Month]bool{}
	for {
		tok, err := dec.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			return nil, err
		}
		start, ok := tok.(xml.StartElement)
		if !ok || start.Name.Local != "table" {
			continue
		}
		var title string
		for _, a := range start.Attr {
			if a.Name.Local == "name" {
				title = a.Value
			}
		}
		date, err := time.Parse("January", title)
		if err != nil {
			date, err = time.Parse("2006-01", title)
			if err != nil || date.Year() != year {
				return nil, fmt.Errorf("unsupported sheet %q, expected an English month name", title)
			}
		}
		if seen[date.Month()] {
			return nil, fmt.Errorf("duplicate month %q", title)
		}
		seen[date.Month()] = true
		date = time.Date(year, date.Month(), 1, 0, 0, 0, 0, time.UTC)
		if err := data.readMonth(dec, date); err != nil {
			return nil, fmt.Errorf("%s: %w", title, err)
		}
	}
	if input.N == 0 {
		return nil, errors.New("spreadsheet too large")
	}
	if len(data.Values) == 0 && len(data.Categories) == 0 {
		return nil, errors.New("no daily amounts found in the selected spreadsheet")
	}
	payload, err := json.Marshal(data)
	if len(payload) > 8<<20 {
		return nil, errors.New("import exceeds 8 MiB")
	}
	return payload, err
}

func (data *importFile) readMonth(dec *xml.Decoder, date time.Time) error {
	days := date.AddDate(0, 1, -1).Day()
	row, total := 0, 0
	seen := map[string]bool{}
	done := false
	for {
		tok, err := dec.Token()
		if err != nil {
			return err
		}
		if end, ok := tok.(xml.EndElement); ok && end.Name.Local == "table" {
			if !done {
				return errors.New("missing Current balance or Total rows")
			}
			return nil
		}
		start, ok := tok.(xml.StartElement)
		if !ok {
			continue
		}
		if done || start.Name.Local == "table" {
			if err = dec.Skip(); err != nil {
				return err
			}
			continue
		}
		if start.Name.Local != "table-row" {
			continue
		}
		var raw odsRow
		if err = dec.DecodeElement(&raw, &start); err != nil {
			return err
		}
		if len(raw.Covered) > 0 {
			return fmt.Errorf("merged cells in row %d", row+1)
		}
		var cells [33]odsCell
		n := 0
		for _, c := range raw.Cells {
			for i := 0; i < max(1, c.Repeat) && n < len(cells); i++ {
				cells[n] = c
				n++
			}
			if n == len(cells) {
				break
			}
		}
		if raw.Repeat > 10000 {
			return errors.New("too many repeated rows")
		}
		for k := 0; k < max(1, raw.Repeat); k++ {
			row++
			label := strings.TrimSpace(cells[0].Text)
			if row <= 3 {
				continue
			}
			if row == 4 {
				expected := "UAH"
				if strings.HasSuffix(data.File, "-EUR.ods") {
					expected = "EUR"
				}
				if label != expected && !(label == "" && expected == "UAH") {
					return fmt.Errorf("expected currency %s in A4, found %q", expected, label)
				}
				for i := 1; i <= days; i++ {
					v, err := strconv.ParseFloat(cells[i].Value, 64)
					if err != nil || v != float64(i) {
						return fmt.Errorf("expected day %d at %s4", i, col(i))
					}
				}
				continue
			}
			kind := "expense"
			switch {
			case total == 0 && label == "Total -" && cells[1].Formula != "":
				total = row
				continue
			case total > 0 && row == total+1:
				if label != "Total +" {
					return errors.New("expected Total + below Total -")
				}
				kind = "income"
				label = ""
			case total > 0 && label == "Current balance":
				done = true
			case total > 0 && row == total+2 && label == "Adjustments":
				kind = "adjustment"
				label = ""
			case total > 0 && label != "":
				return fmt.Errorf("unexpected row %d", row)
			case label != "":
				if len(utf16.Encode([]rune(label))) > 24 || seen[strings.ToLower(label)] {
					return fmt.Errorf("invalid or duplicate category in A%d", row)
				}
				seen[strings.ToLower(label)] = true
				data.Categories = append(data.Categories, sheetCategory{date.Format("2006-01"), label})
				if len(data.Categories) > 10000 {
					return errors.New("too many categories")
				}
			}
			if done {
				break
			}
			for i := 1; i <= 32; i++ {
				c := cells[i]
				if c.Value == "" && c.Type == "" && c.Formula == "" && strings.TrimSpace(c.Text) == "" {
					continue
				}
				where := col(i) + strconv.Itoa(row)
				if i > days || kind == "expense" && label == "" {
					return fmt.Errorf("unexpected amount at %s", where)
				}
				value := dailyValue{Date: date.AddDate(0, 0, i-1).Format(time.DateOnly), Kind: kind, Name: label}
				if kind == "expense" && c.Formula != "" {
					parts, err := expenseParts(c.Formula)
					if err != nil {
						return fmt.Errorf("%s: use only positive amounts added together, e.g. =302+99", where)
					}
					value.Parts = parts
					value.Cents = sum(parts)
					data.Version = 2
					data.transactions += len(parts)
				} else {
					v, err := strconv.ParseFloat(c.Value, 64)
					cents := math.Round(v * 100)
					if err != nil || math.IsNaN(v) || math.Abs(cents) > 999999999999 || math.Abs(v*100-cents) > 0.0002 || cents < 0 && kind != "adjustment" || c.Formula != "" || (c.Type != "float" && c.Type != "currency") {
						return fmt.Errorf("%s: enter a numeric amount with at most two decimal places, without formulas", where)
					}
					if kind == "expense" {
						cents = -cents
					}
					value.Cents = int64(cents)
					data.transactions++
				}
				data.Values = append(data.Values, value)
				if data.transactions > 50000 {
					return errors.New("too many daily amounts")
				}
			}
		}
	}
}
