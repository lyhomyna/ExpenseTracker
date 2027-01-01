package main

import (
	_ "embed"
	"fmt"
	"strconv"
	"strings"
	"time"
)

// These resources contain formatting from template.ods, without its sample data.
//
//go:embed styles.xml
var styles string

//go:embed chart.xml
var chartTemplate string

//go:embed chart-styles.xml
var chartStyles string

type workbook struct {
	sheet
	currency string
	charts   []string
}

func (b *sheet) blank() { b.WriteString("<table:table-cell/>") }
func (b *sheet) gap()   { b.begin(); b.blank(); b.end() }
func (b *sheet) pair(name string, value int64, formula string) {
	b.begin()
	b.label(name, "ce1")
	b.number(value, "Default", formula)
	b.end()
}

func sum(values []int64) int64 {
	var result int64
	for _, v := range values {
		result += v
	}
	return result
}

func (m month) write(book *workbook, names map[string]string, start int64) int64 {
	b := &book.sheet
	date, _ := time.Parse("2006-01", m.Date)
	name := date.Month().String()
	fmt.Fprintf(b, `<table:table table:name="%s" table:style-name="ta1"><table:table-column table:style-name="co1" table:default-cell-style-name="ce4"/><table:table-column table:style-name="co2" table:number-columns-repeated="%d" table:default-cell-style-name="ce4"/>`, name, m.days)
	const first = 5
	expenseRow := first + len(m.Categories) + 2
	balanceRow := expenseRow + 4
	summaryRow := balanceRow + 3
	last := col(m.days)
	spent := make([]int64, m.days)
	for _, id := range m.Categories {
		for i, v := range m.amounts[id] {
			spent[i] += v
		}
	}
	end := start + sum(m.income) + sum(m.adjust) - sum(spent)
	b.pair("Start", start, "")
	b.pair("End", end, fmt.Sprintf("[.%s%d]", last, balanceRow))
	b.gap()
	b.begin()
	if book.currency == "" {
		b.blank()
	} else {
		b.label(book.currency, "ce1")
	}
	for i := 1; i <= m.days; i++ {
		day := strconv.Itoa(i)
		b.cell(day, "ce1", "float", ` office:value="`+day+`"`)
	}
	b.end()

	// Empty input cells stay blank as in the template. Daily totals remain editable formulas.
	daily := func(label string, values []int64, expenses bool, parts map[int][]int64) {
		b.begin()
		b.label(label, "ce1")
		for i, v := range values {
			if expenses {
				formula := "0"
				if len(m.Categories) > 0 {
					c := col(i + 1)
					formula = fmt.Sprintf("SUM([.%s%d:.%s%d])", c, first, c, first+len(m.Categories)-1)
				}
				b.number(v, "ce2", formula)
			} else if len(parts[i]) > 1 {
				terms := make([]string, len(parts[i]))
				for j, amount := range parts[i] {
					terms[j] = strings.TrimSuffix(money(amount), ".00")
				}
				b.number(v, "ce2", strings.Join(terms, "+"))
			} else if v == 0 {
				b.blank()
			} else {
				b.number(v, "ce2", "")
			}
		}
		b.end()
	}
	for _, id := range m.Categories {
		daily(names[id], m.amounts[id], false, m.parts[id])
	}
	b.gap()
	b.gap()
	daily("Total -", spent, true, nil)
	daily("Total +", m.income, false, nil)
	hasAdjustments := false
	for _, v := range m.adjust {
		if v != 0 {
			hasAdjustments = true
			break
		}
	}
	if hasAdjustments {
		daily("Adjustments", m.adjust, false, nil)
	} else {
		b.gap()
	}
	b.gap()
	b.begin()
	b.label("Current balance", "ce1")
	prev := "B1"
	balance := start
	for i, v := range spent {
		c := col(i + 1)
		balance += m.income[i] + m.adjust[i] - v
		formula := fmt.Sprintf("[.%s]-[.%s%d]+[.%s%d]", prev, c, expenseRow, c, expenseRow+1)
		if hasAdjustments {
			formula += fmt.Sprintf("+[.%s%d]", c, expenseRow+2)
		}
		b.number(balance, "ce2", formula)
		prev = c + strconv.Itoa(balanceRow)
	}
	b.end()
	b.gap()
	b.gap()

	rowSum := func(row int) string { return fmt.Sprintf("SUM([.B%d:.%s%d])", row, last, row) }
	for i, id := range m.Categories {
		b.begin()
		b.label(names[id], "ce1")
		b.number(sum(m.amounts[id]), "Default", rowSum(first+i))
		if i == 0 && sum(spent) > 0 {
			book.chart(name, summaryRow, m, names)
		}
		b.end()
	}
	b.gap()
	b.gap()
	b.pair("Total -", sum(spent), rowSum(expenseRow))
	b.pair("Total +", sum(m.income), rowSum(expenseRow+1))
	if hasAdjustments {
		b.pair("Adjustments", sum(m.adjust), rowSum(expenseRow+2))
	}
	b.WriteString("</table:table>")
	return end
}

func (book *workbook) chart(name string, first int, m month, names map[string]string) {
	last := first + len(m.Categories) - 1
	labels := fmt.Sprintf("%s.A%d:%s.A%d", name, first, name, last)
	values := fmt.Sprintf("%s.B%d:%s.B%d", name, first, name, last)
	area := fmt.Sprintf("%s.A%d:%s.B%d", name, first, name, last)
	var points strings.Builder
	var cache sheet
	for i, id := range m.Categories {
		fmt.Fprintf(&points, `<chart:data-point chart:style-name="ch%d"/>`, 8+i%12)
		cache.begin()
		cache.label(names[id], "")
		cache.number(sum(m.amounts[id]), "", "")
		cache.end()
	}
	content := strings.NewReplacer("{{points}}", points.String(), "{{rows}}", cache.String(), "{{labels}}", labels, "{{values}}", values, "{{range}}", area).Replace(chartTemplate)
	book.charts = append(book.charts, content)
	fmt.Fprintf(book, `<table:table-cell><draw:frame table:end-cell-address="%s.J%d" table:end-x="0.8843in" table:end-y="0.1811in" draw:z-index="0" draw:style-name="gr1" draw:text-style-name="P1" svg:width="6.2988in" svg:height="3.5429in" svg:x="0.8087in" svg:y="0.1457in"><draw:object draw:notify-on-update-of-ranges="%s %s" xlink:href="./Chart%d" xlink:type="simple" xlink:show="embed" xlink:actuate="onLoad"/></draw:frame></table:table-cell>`, name, first+15, labels, values, len(book.charts))
}
