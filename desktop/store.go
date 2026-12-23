package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

const chunkSize = 4 << 20
const reserve = 2 << 30

var (
	errConflict = errors.New("文件状态有变化，请重试")
	errFull     = errors.New("磁盘可用空间不足，需预留 2 GB")
	errInvalid  = errors.New("文件信息无效")
	errMismatch = errors.New("校验失败，已保留手机原件")
	hashPattern = regexp.MustCompile("^[a-f0-9]{64}$")
	badChars    = regexp.MustCompile("[\\x00-\\x1f<>:\"/\\\\|?*\\x7f\\x{202a}-\\x{202e}\\x{2066}-\\x{2069}]")
)

func random(n int) string {
	b := make([]byte, n)
	if _, e := rand.Read(b); e != nil {
		panic(e)
	}
	return hex.EncodeToString(b)
}
func digest(b []byte) string { d := sha256.Sum256(b); return hex.EncodeToString(d[:]) }
func clean(s string, n int) string {
	r := []rune(badChars.ReplaceAllString(s, "_"))
	if len(r) > n {
		r = r[:n]
	}
	return strings.Trim(string(r), " .")
}
func atomicWrite(path string, data []byte) error {
	f, err := os.CreateTemp(filepath.Dir(path), ".save-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	if _, err = f.Write(data); err == nil {
		err = f.Sync()
	}
	if e := f.Close(); err == nil {
		err = e
	}
	if err != nil {
		return err
	}
	return os.Rename(f.Name(), path)
}

type Meta struct {
	Hash     string
	Size     int64
	Name     string
	Album    string
	Modified int64
}

var media = map[string]bool{"jpg": true, "jpeg": true, "png": true, "heic": true, "heif": true, "webp": true, "gif": true, "avif": true, "dng": true, "mp4": true, "mov": true, "m4v": true, "3gp": true, "mkv": true, "webm": true, "avi": true}
var albums = map[string]string{"Camera": "相机", "Screenshots": "截屏", "WeiXin": "微信图片", "Movies": "视频", "Pictures": "其他图片", "Download": "下载"}

func (m Meta) valid() bool {
	ext := strings.ToLower(strings.TrimPrefix(filepath.Ext(m.Name), "."))
	return hashPattern.MatchString(m.Hash) && m.Size > 0 && m.Size <= 128<<30 && media[ext] && albums[m.Album] != "" && m.Modified > 0 && m.Modified <= time.Now().UnixMilli() && !strings.HasPrefix(m.Name, ".") && !badChars.MatchString(m.Name)
}
func (m Meta) destination() string {
	t := time.UnixMilli(m.Modified)
	ext := filepath.Ext(m.Name)
	stem := clean(strings.TrimSuffix(m.Name, ext), 68)
	if stem == "" || !filepath.IsLocal(stem+ext) {
		stem = "Media_" + m.Hash[:10]
	}
	return filepath.Join(t.Format("2006"), t.Format("01"), albums[m.Album], stem+ext)
}

type Result struct {
	Offset   int64
	Verified bool
	Hash     string
	Added    bool
}
type Vault struct {
	root  *os.Root
	dir   string
	space func(string) uint64
}

func openVault(dir string) (*Vault, error) {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, err
	}
	root, e := os.OpenRoot(dir)
	if e != nil {
		return nil, e
	}
	if e = root.MkdirAll(".guijia", 0700); e != nil {
		root.Close()
		return nil, e
	}
	return &Vault{root, dir, freeBytes}, nil
}
func (v *Vault) close()          { v.root.Close() }
func tmp(hash string) string     { return filepath.Join(".guijia", hash+".part") }
func receipt(hash string) string { return filepath.Join(".guijia", hash+".path") }
func (v *Vault) verify(path string, m Meta) bool {
	if !filepath.IsLocal(path) {
		return false
	}
	f, e := v.root.Open(path)
	if e != nil {
		return false
	}
	defer f.Close()
	st, e := f.Stat()
	if e != nil || !st.Mode().IsRegular() || st.Size() != m.Size {
		return false
	}
	h := sha256.New()
	n, e := io.CopyBuffer(h, f, make([]byte, 256<<10))
	return e == nil && n == m.Size && hex.EncodeToString(h.Sum(nil)) == m.Hash
}

// Only a new read of the final file can authorize a phone-side cleanup.
func (v *Vault) proof(m Meta) bool {
	b, e := v.root.ReadFile(receipt(m.Hash))
	return e == nil && v.verify(string(b), m)
}
func (v *Vault) offset(hash string) (int64, error) {
	st, err := v.root.Stat(tmp(hash))
	if os.IsNotExist(err) {
		return 0, nil
	}
	if err != nil {
		return 0, err
	}
	if !st.Mode().IsRegular() {
		return 0, errInvalid
	}
	return st.Size(), nil
}
func (v *Vault) start(m Meta) (Result, error) {
	if !m.valid() {
		return Result{}, errInvalid
	}
	if v.proof(m) {
		return Result{m.Size, true, m.Hash, false}, nil
	}
	off, err := v.offset(m.Hash)
	if err != nil {
		return Result{}, err
	}
	if off > m.Size {
		return Result{}, errConflict
	}
	if v.space(v.dir) < reserve+uint64(m.Size-off) {
		return Result{}, errFull
	}
	data, _ := json.Marshal(m)
	if err = v.root.WriteFile(tmp(m.Hash)+".json", data, 0600); err != nil {
		return Result{}, err
	}
	return Result{Offset: off}, nil
}
func (v *Vault) pending(hash string) (Meta, error) {
	var m Meta
	if !hashPattern.MatchString(hash) {
		return m, errInvalid
	}
	b, e := v.root.ReadFile(tmp(hash) + ".json")
	if e != nil || json.Unmarshal(b, &m) != nil || m.Hash != hash || !m.valid() {
		return m, errConflict
	}
	return m, nil
}
func (v *Vault) append(m Meta, off int64, src io.Reader, length int64) (Result, error) {
	if length < 1 || length > chunkSize || off < 0 || off > m.Size-length {
		return Result{}, errInvalid
	}
	if v.space(v.dir) < reserve+uint64(length) {
		return Result{}, errFull
	}
	f, e := v.root.OpenFile(tmp(m.Hash), os.O_WRONLY|os.O_CREATE, 0600)
	if e != nil {
		return Result{}, e
	}
	defer f.Close()
	// An interrupted commit can leave an NTFS link to an already published file.
	if !singleLink(f) {
		_ = f.Close()
		_ = v.root.Remove(tmp(m.Hash))
		return Result{}, errConflict
	}
	pos, e := f.Seek(0, io.SeekEnd)
	if e != nil || pos != off {
		return Result{}, errConflict
	}
	n, e := io.CopyN(f, src, length)
	if e != nil {
		_ = f.Truncate(off)
		return Result{}, e
	}
	return Result{Offset: off + n}, nil
}

func (v *Vault) commit(m Meta) (Result, error) {
	part := tmp(m.Hash)
	off, e := v.offset(m.Hash)
	if e != nil || off != m.Size {
		return Result{}, errConflict
	}
	f, e := v.root.OpenFile(part, os.O_WRONLY, 0600)
	if e != nil {
		return Result{}, e
	}
	e = f.Sync()
	f.Close()
	if e != nil {
		return Result{}, e
	}
	if !v.verify(part, m) {
		_ = v.root.Remove(part)
		return Result{}, errMismatch
	}
	base := m.destination()
	if e = v.root.MkdirAll(filepath.Dir(base), 0700); e != nil {
		return Result{}, e
	}
	for i := 0; i < 100; i++ {
		name := base
		if i > 0 {
			ext := filepath.Ext(base)
			name = fmt.Sprintf("%s_%s_%d%s", strings.TrimSuffix(base, ext), m.Hash[:8], i, ext)
		}
		added := false
		if _, err := v.root.Stat(name); os.IsNotExist(err) {
			// NTFS hard link publishes the verified file atomically and never replaces a target.
			if err = v.root.Link(part, name); err != nil {
				if os.IsExist(err) {
					continue
				}
				if v.space(v.dir) < reserve+uint64(m.Size) {
					return Result{}, errFull
				}
				if err = v.copyNew(part, name); err != nil {
					return Result{}, err
				}
			}
			t := time.UnixMilli(m.Modified)
			_ = v.root.Chtimes(name, t, t)
			added = true
		} else if err != nil {
			return Result{}, err
		}
		if !v.verify(name, m) {
			if added {
				return Result{}, errMismatch
			}
			continue
		}
		if e = v.root.Remove(part); e != nil {
			return Result{}, e
		}
		if e = v.root.WriteFile(receipt(m.Hash), []byte(name), 0600); e != nil {
			return Result{}, e
		}
		_ = v.root.Remove(part + ".json")
		return Result{m.Size, true, m.Hash, added}, nil
	}
	return Result{}, errConflict
}
func (v *Vault) copyNew(src, dst string) error {
	f, e := v.root.Open(src)
	if e != nil {
		return e
	}
	defer f.Close()
	w, e := v.root.OpenFile(dst, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if e != nil {
		return e
	}
	_, e = io.Copy(w, f)
	if e == nil {
		e = w.Sync()
	}
	if err := w.Close(); e == nil {
		e = err
	}
	if e != nil {
		_ = v.root.Remove(dst)
	}
	return e
}
