package main

import (
	"fmt"
	"os"
	"testing"
	"time"
)

func TestJournalLimits(t *testing.T) {
	home := t.TempDir()
	j := openJournal(home)
	now := time.Now()
	const run = "2eb332ed-bd87-43f9-b18e-6754ce08e4ce"
	j.update("one", run, nil)
	j.update("one", run, func(m *Migration) { m.Count++; m.Bytes += 50 })
	j.flush()
	if len(openJournal(home).report("one").Rows) != 1 {
		t.Fatal("missing checkpoint")
	}
	j.mu.Lock()
	for i := 0; i < journalLimit; i++ {
		id := fmt.Sprintf("2eb332ed-bd87-43f9-b18e-%012x", i)
		j.rows["one:"+id] = Migration{Device: "one", Run: id, End: now.Add(-time.Duration(i+1) * time.Minute).UnixMilli()}
	}
	j.mu.Unlock()
	j.flush()
	capped := openJournal(home)
	rows := capped.report("one").Rows
	if len(rows) != journalLimit || rows[0].Count != 1 || rows[0].Finished {
		t.Fatal("lost newest or marked as finished")
	}
	capped.prune(now.Add(journalAge + time.Hour))
	capped.flush()
	if len(openJournal(home).report("one").Rows) != 0 {
		t.Fatal("expired rows retained")
	}
}

func TestJournalPreservesCorruptFile(t *testing.T) {
	dir := t.TempDir()
	file := openJournal(dir).path
	must(t, os.WriteFile(file, []byte("broken"), 0600))
	j := openJournal(dir)
	j.update("one", "2eb332ed-bd87-43f9-b18e-6754ce08e4ce", nil)
	j.flush()
	raw, e := os.ReadFile(file)
	must(t, e)
	if string(raw) != "broken" || j.report("one").Warning == "" {
		t.Fatal("damaged log overwritten or hidden")
	}
}
