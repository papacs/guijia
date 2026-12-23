package main

import (
	"context"
	"embed"
	"encoding/base64"
	"encoding/json"
	"errors"
	"maps"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	qr "github.com/skip2/go-qrcode"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

//go:embed web
var web embed.FS

//go:embed icon.ico
var icon []byte

func singleLink(f *os.File) bool {
	var info windows.ByHandleFileInformation
	return windows.GetFileInformationByHandle(windows.Handle(f.Fd()), &info) == nil && info.NumberOfLinks <= 1
}

func freeBytes(dir string) uint64 {
	path, e := windows.UTF16PtrFromString(dir)
	if e != nil {
		return 0
	}
	var avail uint64
	if windows.GetDiskFreeSpaceEx(path, &avail, nil, nil) != nil {
		return 0
	}
	return avail
}

type App struct {
	r       *receiver
	indexMu sync.Mutex
}
type Summary struct {
	Dir, Name, Issue               string
	Active, Paused, Login, Pairing bool
	IPs                            []string
	Phones                         []Device
	LastSeen                       map[string]int64
	Bytes, Count                   int64
	Free                           uint64
	Busy                           int
}

func (a *App) State() Summary {
	s := a.r
	s.mu.Lock()
	out := Summary{Dir: s.state.Dir, Name: s.host, Issue: s.problem, Paused: s.state.Paused, Active: s.server != nil, Pairing: s.code != "" && time.Now().Before(s.expires), Busy: len(s.busy)}
	out.Phones = s.devices()
	out.LastSeen = maps.Clone(s.lastSeen)
	for _, p := range out.Phones {
		out.Bytes += p.Bytes
		out.Count += p.Count
	}
	s.mu.Unlock()
	sort.Slice(out.Phones, func(i, j int) bool { return out.Phones[i].ID < out.Phones[j].ID })
	if out.Dir != "" {
		out.Free = freeBytes(out.Dir)
	}
	out.IPs = ips()
	k, e := registry.OpenKey(registry.CURRENT_USER, runKey, registry.QUERY_VALUE)
	if e == nil {
		defer k.Close()
		_, _, e = k.GetStringValue("GuiJia")
		out.Login = e == nil
	}
	return out
}
func (a *App) setDir(p string) error {
	var e error
	if !filepath.IsAbs(p) || strings.HasPrefix(p, "\\\\") || freeBytes(p) <= reserve {
		return errors.New("请选择可用空间大于 2 GB 的本机目录")
	}
	s := a.r
	s.mu.Lock()
	if len(s.busy) > 0 {
		s.mu.Unlock()
		return errors.New("传输正在进行，请稍后更改目录")
	}
	prev := s.state.Dir
	s.state.Dir = p
	s.problem = ""
	if e = s.save(); e != nil {
		s.state.Dir = prev
	}
	s.mu.Unlock()
	if e != nil {
		return e
	}
	return s.listen()
}
func (a *App) Open() error {
	return a.OpenDevice("")
}

func (a *App) OpenDevice(id string) error {
	return a.openDevice(id, false)
}
func (a *App) OpenHistory(id string) error {
	if id == "" {
		return errors.New("请选择设备")
	}
	return a.openDevice(id, true)
}
func (a *App) openDevice(id string, historical bool) error {
	a.r.mu.Lock()
	p := a.r.state.Dir
	if id != "" && p != "" {
		dir := ""
		for _, device := range a.r.devices() {
			if device.ID == id && validFolder(device.Folder) {
				dir = filepath.Join(p, device.Folder)
				if historical {
					dir = filepath.Join(dir, legacyFolder)
				}
				break
			}
		}
		p = dir
	}
	a.r.mu.Unlock()
	if p == "" {
		return errors.New("请先设置目录")
	}
	if st, e := os.Stat(p); e != nil || !st.IsDir() {
		if id != "" {
			return errors.New("还没有收到文件，或设备目录暂不可用")
		}
		return errors.New("归档盘不可用")
	}
	return exec.Command(filepath.Join(os.Getenv("WINDIR"), "explorer.exe"), p).Start()
}
func (a *App) Rename(id, label string) error {
	s := a.r
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, devices := range []map[string]Device{s.state.Phones, s.state.Retired} {
		for key, p := range devices {
			if p.ID != id {
				continue
			}
			old := p
			p.Alias = strings.TrimSpace(label)
			if len([]rune(p.Alias)) > 24 || badChars.MatchString(p.Alias) {
				return errors.New("请输入 24 字以内的名称，去掉换行、斜杠或其他特殊符号")
			}
			if p.Alias == old.Alias {
				return nil
			}
			devices[key] = p
			if err := s.save(); err != nil {
				devices[key] = old
				return errors.New("保存备注失败，请检查电脑磁盘")
			}
			return nil
		}
	}
	return errors.New("设备已解除配对，请刷新后重试")
}
func (a *App) QR(ip, owner string) (string, error) {
	s := a.r
	valid := false
	for _, v := range ips() {
		if v == ip {
			valid = true
		}
	}
	if !valid {
		return "", errors.New("请选择连接家庭网络的 IPv4 地址")
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.server == nil || s.state.Paused {
		return "", errors.New("请先启动接收服务")
	}
	if owner != "" {
		found := false
		for _, d := range s.devices() {
			if d.ID == owner && d.Owner == "" {
				found = true
				break
			}
		}
		if !found {
			return "", errors.New("未找到该成员，请刷新后重试")
		}
	}
	s.pairOwner = owner
	s.code = random(24)
	s.expires = time.Now().Add(5 * time.Minute)
	b, _ := json.Marshal(map[string]string{"app": "guijia1", "ip": ip, "pin": s.pin, "code": s.code})
	png, e := qr.Encode(string(b), qr.Medium, 384)
	return "data:image/png;base64," + base64.StdEncoding.EncodeToString(png), e
}
func (a *App) CancelQR() { a.r.mu.Lock(); a.r.code = ""; a.r.mu.Unlock() }
func (a *App) Pause(pause bool) error {
	s := a.r
	s.mu.Lock()
	defer s.mu.Unlock()
	old := s.state.Paused
	s.state.Paused = pause
	s.code = ""
	if e := s.save(); e != nil {
		s.state.Paused = old
		return e
	}
	return nil
}
func (a *App) Revoke(id string) error {
	s := a.r
	s.mu.Lock()
	defer s.mu.Unlock()
	for k, p := range s.state.Phones {
		if id == p.ID {
			if s.busy[k] {
				return errors.New("正在传输，请先暂停接收再重试")
			}
			delete(s.state.Phones, k)
			old := p
			p.Revoked = true
			s.state.Retired[p.ID] = p
			if e := s.save(); e != nil {
				delete(s.state.Retired, p.ID)
				s.state.Phones[k] = old
				return e
			}
			delete(s.lastSeen, p.ID)
			return nil
		}
	}
	return nil
}

const runKey = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"

func (a *App) Login(enable bool) error {
	k, _, e := registry.CreateKey(registry.CURRENT_USER, runKey, registry.SET_VALUE)
	if e != nil {
		return e
	}
	defer k.Close()
	if !enable {
		return k.DeleteValue("GuiJia")
	}
	exe, e := os.Executable()
	if e != nil {
		return e
	}
	return k.SetStringValue("GuiJia", "\""+exe+"\" --tray")
}
func stop(srv *http.Server) {
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	_ = srv.Shutdown(ctx)
}
