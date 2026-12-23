package main

import (
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"syscall"
)

const legacyFolder = "历史归档"

type LegacyGroup struct {
	DeviceID, Folder                              string
	Count, Videos, Bytes, Earliest, Latest, Empty int64
	Partial                                       bool
}

// Never follow junctions, shortcut links or hidden cache trees in manually imported folders.
func legacyVisible(f fs.FileInfo) bool {
	flags, ok := f.Sys().(*syscall.Win32FileAttributeData)
	return ok && flags.FileAttributes&(syscall.FILE_ATTRIBUTE_REPARSE_POINT|syscall.FILE_ATTRIBUTE_HIDDEN|syscall.FILE_ATTRIBUTE_SYSTEM) == 0 &&
		f.Mode()&os.ModeSymlink == 0 && !strings.HasPrefix(f.Name(), ".") &&
		!(f.IsDir() && (strings.EqualFold(f.Name(), "cache") || strings.EqualFold(f.Name(), "thumbnails")))
}

func validFolder(name string) bool {
	return filepath.IsLocal(name) && filepath.Base(name) == name && strings.HasPrefix(name, "Phone-")
}

func scanGroup(path string, g *LegacyGroup) {
	// Virtual receipts would risk treating historical files as verified phone uploads.
	// This index reads directory metadata only and is never used by Vault.proof.
	err := filepath.WalkDir(path, func(file string, d fs.DirEntry, err error) error {
		if err != nil {
			g.Partial = true
			return nil
		}
		if !d.IsDir() && !media[strings.ToLower(strings.TrimPrefix(filepath.Ext(d.Name()), "."))] {
			return nil
		}
		st, e := d.Info()
		if e != nil {
			g.Partial = true
		}
		// Keep empty media placeholders out of the usable totals, even if dot-prefixed.
		if e == nil && st.Mode().IsRegular() && st.Size() == 0 {
			if flags, ok := st.Sys().(*syscall.Win32FileAttributeData); ok && flags.FileAttributes&syscall.FILE_ATTRIBUTE_REPARSE_POINT == 0 {
				g.Empty++
			}
			return nil
		}
		if e != nil || !legacyVisible(st) {
			if d.IsDir() {
				return filepath.SkipDir
			}
			return nil
		}
		if d.IsDir() {
			if _, err := os.Lstat(filepath.Join(file, ".nomedia")); err == nil || !os.IsNotExist(err) {
				if err != nil {
					g.Partial = true
				}
				return filepath.SkipDir
			}
			return nil
		}
		if !st.Mode().IsRegular() {
			return nil
		}
		switch strings.ToLower(filepath.Ext(d.Name())) {
		case ".mp4", ".mov", ".m4v", ".3gp", ".mkv", ".webm", ".avi":
			g.Videos++
		}
		g.Count++
		g.Bytes += st.Size()
		if t := st.ModTime().UnixMilli(); t > 0 {
			extend(&g.Earliest, &g.Latest, t)
		}
		return nil
	})
	if err != nil {
		g.Partial = true
	}
}

func scanLegacy(dir string, phones []Device) ([]LegacyGroup, error) {
	groups := []LegacyGroup{}
	if dir == "" {
		return groups, nil
	}
	for _, p := range phones {
		if !validFolder(p.Folder) {
			continue
		}
		deviceRoot := filepath.Join(dir, p.Folder)
		base := filepath.Join(deviceRoot, legacyFolder)
		visible := true
		for _, path := range []string{deviceRoot, base} {
			st, e := os.Lstat(path)
			if e != nil && !os.IsNotExist(e) {
				return nil, errors.New("历史目录暂不可读，请检查磁盘")
			}
			if e != nil || !st.IsDir() || !legacyVisible(st) {
				visible = false
				break
			}
		}
		if !visible {
			continue
		}
		children, e := os.ReadDir(base)
		if e != nil {
			return nil, errors.New("无法读取历史归档")
		}
		for _, d := range children {
			if !d.IsDir() {
				continue
			}
			st, e := d.Info()
			if e != nil {
				return nil, errors.New("历史归档目录已变化，请刷新")
			}
			if !legacyVisible(st) {
				continue
			}
			g := LegacyGroup{DeviceID: p.ID, Folder: d.Name()}
			scanGroup(filepath.Join(base, d.Name()), &g)
			groups = append(groups, g)
		}
	}
	return groups, nil
}

// Called on first display and explicit refresh, never in the periodic State poll.
func (a *App) LocalArchive() ([]LegacyGroup, error) {
	a.indexMu.Lock()
	defer a.indexMu.Unlock()
	a.r.mu.Lock()
	dir, phones := a.r.state.Dir, a.r.devices()
	a.r.mu.Unlock()
	return scanLegacy(dir, phones)
}
