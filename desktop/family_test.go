package main

import (
	"golang.org/x/sys/windows"
	"reflect"
	"strings"
	"testing"
)

func TestFamilyLabels(t *testing.T) {
	dir := t.TempDir()
	s, err := newReceiver(dir, "Family")
	must(t, err)
	a := App{r: s}
	one := Device{ID: "one", Name: "Android", Folder: "Phone-Android-one", Count: 12}
	two := Device{ID: "two", Name: "Android", Folder: "Phone-Android-two"}
	s.state.Phones["a"] = one
	s.state.Phones["b"] = two
	must(t, a.Rename("two", "  妈妈  "))
	if a.Rename("two", strings.Repeat("名", 25)) == nil {
		t.Fatal("silently changed long name")
	}
	again, err := newReceiver(dir, "Family")
	must(t, err)
	two.Alias = "妈妈"
	if !reflect.DeepEqual(again.state.Phones["b"], two) || !reflect.DeepEqual(again.state.Phones["a"], one) {
		t.Fatal("alias must not alter identity, directory or other phone")
	}
	if a.Rename("unknown", "test") == nil {
		t.Fatal("unknown accepted")
	}
	must(t, a.Rename("two", ""))
	if s.state.Phones["b"].Alias != "" {
		t.Fatal("alias not cleared")
	}
}
func TestHomeAdapterFirst(t *testing.T) {
	list := rankIPs([]candidate{{"vm", 6, false}, {"tunnel", 53, true}, {"wired", 6, true}, {"wifi", windows.IF_TYPE_IEEE80211, true}, {"wired", 6, true}})
	if strings.Join(list, ",") != "wifi,wired,tunnel,vm" {
		t.Fatal(list)
	}
}

func TestActivityStats(t *testing.T) {
	p := Device{}
	m := demo("hello")
	stamp := m.Modified
	p.received("first", m, 100)
	historyBefore := p.Recent
	m.Modified -= 86400000
	p.received("first", m, 120)
	if historyBefore[0].Count != 1 || len(p.Recent) != 1 || p.Recent[0].Bytes != 10 || p.Recent[0].Start != 100 || p.Recent[0].End != 120 {
		t.Fatal(p)
	}
	for i := 0; i < historyDepth+2; i++ {
		p.received(string(rune(65+i)), m, 150+int64(i))
	}
	if len(p.Recent) != historyDepth || p.Latest != stamp || p.Earliest != m.Modified || p.Count != historyDepth+4 {
		t.Fatal("rollover changed totals")
	}
}

func TestLegacyDeviceCounts(t *testing.T) {
	p := Device{ID: "old", Count: 20, Bytes: 200}
	p.received("", demo("ten"), 100)
	p.received("", demo("two"), 200)
	p.received("", demo("one"), 1600)
	if p.Count != 23 || p.Bytes != 209 || len(p.Recent) != 2 || p.Recent[1].Count != 2 {
		t.Fatal("legacy batch grouping", p)
	}
}
