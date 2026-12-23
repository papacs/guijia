package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"regexp"
	"strconv"
)

// This directory is next to the executable, never the family archive. The
// client cannot choose a path. Only paired phones may request an update.
type androidVersion struct {
	Code    int
	Version string
	Hash    string
	Size    int64
}

var previewName = regexp.MustCompile("^[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,4}-preview$")
var noUpdate = errors.New("未提供可用安装包")

func openPackage(root *os.Root, name string) (*os.File, error) {
	st, err := root.Lstat(name)
	if err != nil || !st.Mode().IsRegular() {
		return nil, noUpdate
	}
	f, err := root.Open(name)
	if err != nil {
		return nil, noUpdate
	}
	opened, err := f.Stat()
	if err != nil || !os.SameFile(opened, st) || !singleLink(f) {
		f.Close()
		return nil, noUpdate
	}
	return f, nil
}

func (s *receiver) androidUpdate(w http.ResponseWriter, download bool) {
	unavailable := func() { fail(w, 404, noUpdate.Error()) }
	if s.updates == "" {
		unavailable()
		return
	}
	root, err := os.OpenRoot(s.updates)
	if err != nil {
		unavailable()
		return
	}
	defer root.Close()
	meta, err := openPackage(root, "GuiJia-update.json")
	if err != nil {
		unavailable()
		return
	}
	defer meta.Close()
	var info androidVersion
	data, err := io.ReadAll(io.LimitReader(meta, 4097))
	if err != nil || len(data) > 4096 || json.Unmarshal(data, &info) != nil || info.Code <= 0 ||
		!previewName.MatchString(info.Version) || !hashPattern.MatchString(info.Hash) || info.Size <= 0 || info.Size > 80<<20 {
		unavailable()
		return
	}
	apk, err := openPackage(root, "GuiJia-"+info.Version+".apk")
	if err != nil {
		unavailable()
		return
	}
	defer apk.Close()
	st, err := apk.Stat()
	if err != nil || st.Size() != info.Size {
		unavailable()
		return
	}
	if !download {
		reply(w, 200, info)
		return
	}
	h := sha256.New()
	if _, err = io.CopyN(h, apk, info.Size); err != nil || hex.EncodeToString(h.Sum(nil)) != info.Hash {
		unavailable()
		return
	}
	if _, err = apk.Seek(0, io.SeekStart); err != nil {
		unavailable()
		return
	}
	w.Header().Set("Content-Length", strconv.FormatInt(info.Size, 10))
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Type", "application/vnd.android.package-archive")
	_, _ = io.CopyN(w, apk, info.Size)
}
