package main

import (
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestLegacyFolders(t *testing.T) {
	r, e := newReceiver(t.TempDir(), "Test")
	must(t, e)
	p := Device{ID: "dev", Folder: "Phone-Test-dev", Count: 10, Bytes: 10}
	r.state.Dir = t.TempDir()
	r.state.Phones["token"] = p
	r.state.Phones["other"] = Device{ID: "other", Folder: "Phone-Other"}
	a := App{r: r}
	base := filepath.Join(r.state.Dir, p.Folder, legacyFolder)
	older := time.Date(2022, 8, 1, 0, 0, 0, 0, time.Local)
	newer := time.Date(2025, 3, 1, 0, 0, 0, 0, time.Local)
	write := func(path, txt string, when time.Time) {
		t.Helper()
		full := filepath.Join(base, path)
		must(t, os.MkdirAll(filepath.Dir(full), 0700))
		must(t, os.WriteFile(full, []byte(txt), 0600))
		must(t, os.Chtimes(full, when, when))
	}
	write("旧相册/相机/a.JPG", "new", newer)
	write("旧相册/a.mp4", "oldvideo", older)
	write("旧相册/.zero.mp4", "", older)
	write("旧相册/.hidden/a.jpg", "skip", older)
	write("旧相册/cache/a.png", "skip", older)
	write("旧相册/private/.nomedia", "", older)
	write("旧相册/private/img.jpg", "skip", older)
	write("旧相册/record.csv", "ignore", older)
	write("notes.csv", "ignore", older)
	first, e := a.LocalArchive()
	must(t, e)
	if len(first) != 1 || first[0] != (LegacyGroup{DeviceID: p.ID, Folder: "旧相册", Count: 2, Videos: 1, Empty: 1, Bytes: 11, Earliest: older.UnixMilli(), Latest: newer.UnixMilli()}) {
		t.Fatal(first)
	}
	write("第二批/a.jpg", "old", older)
	next, e := a.LocalArchive()
	must(t, e)
	if len(next) != 2 || a.State().Count != 10 || a.State().Bytes != 10 {
		t.Fatal("history changed live stats", next)
	}
	if _, e := os.Stat(filepath.Join(r.state.Dir, p.Folder, ".guijia")); !os.IsNotExist(e) {
		t.Fatal("history created upload receipts")
	}
}

// Optional read-only verification. Only report totals, never paths, filenames or credentials.
func TestPairedArchiveReadOnly(t *testing.T) {
	if os.Getenv("GUIJIA_CHECK_LOCAL_HISTORY") != "1" {
		t.Skip("local scan disabled")
	}
	home, e := os.UserCacheDir()
	must(t, e)
	r, e := newReceiver(filepath.Join(home, "GuiJia"), "Test")
	must(t, e)
	groups, e := scanLegacy(r.state.Dir, r.devices())
	must(t, e)
	var total LegacyGroup
	for _, g := range groups {
		total.Count += g.Count
		total.Bytes += g.Bytes
		total.Videos += g.Videos
		total.Empty += g.Empty
		if g.Partial {
			t.Error("incomplete scan")
		}
	}
	t.Logf("groups=%d files=%d images=%d videos=%d bytes=%d zero=%d", len(groups), total.Count, total.Count-total.Videos, total.Videos, total.Bytes, total.Empty)
}
