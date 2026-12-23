package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"encoding/pem"
	"errors"
	"io"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"time"
)

const port = "48621"

type Device struct {
	ID, Name, Folder   string
	Alias              string
	Owner              string
	Revoked            bool
	Count, Bytes, Last int64
	Earliest, Latest   int64
	Recent             []Batch
}
type Settings struct {
	Dir     string
	Paused  bool
	Phones  map[string]Device // key is the digest of a device-specific bearer token
	Retired map[string]Device // key is the public device ID, never its credential
}
type receiver struct {
	updates                       string
	log                           *journal
	mu                            sync.Mutex
	state                         Settings
	cfg, host, pin, code, problem string
	pairOwner                     string
	expires                       time.Time
	busy                          map[string]bool
	lastSeen                      map[string]int64 // Recent authenticated contact, in memory only.
	server                        *http.Server
}

func newReceiver(home, host string) (*receiver, error) {
	if e := os.MkdirAll(home, 0700); e != nil {
		return nil, e
	}
	s := &receiver{host: host, cfg: filepath.Join(home, "settings.json"), busy: map[string]bool{}, lastSeen: map[string]int64{}}
	b, e := os.ReadFile(s.cfg)
	if e == nil {
		if e = json.Unmarshal(b, &s.state); e != nil {
			return nil, e
		}
	} else if !os.IsNotExist(e) {
		return nil, e
	}
	if s.state.Phones == nil {
		s.state.Phones = map[string]Device{}
	}
	if s.state.Retired == nil {
		s.state.Retired = map[string]Device{}
	}
	return s, nil
}
func (s *receiver) save() error {
	b, e := json.MarshalIndent(s.state, "", "  ")
	if e != nil {
		return e
	}
	return atomicWrite(s.cfg, b)
}
func loadTLS(path string) (tls.Certificate, error) {
	if b, e := os.ReadFile(path); e == nil {
		return tls.X509KeyPair(b, b)
	} else if !os.IsNotExist(e) {
		return tls.Certificate{}, e
	}
	key, e := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if e != nil {
		return tls.Certificate{}, e
	}
	serial, e := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 125))
	if e != nil {
		return tls.Certificate{}, e
	}
	t := &x509.Certificate{SerialNumber: serial, Subject: pkix.Name{CommonName: "GuiJia Receiver"}, NotBefore: time.Now().Add(-24 * time.Hour), NotAfter: time.Now().AddDate(15, 0, 0), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	der, e := x509.CreateCertificate(rand.Reader, t, t, &key.PublicKey, key)
	if e != nil {
		return tls.Certificate{}, e
	}
	k, e := x509.MarshalECPrivateKey(key)
	if e != nil {
		return tls.Certificate{}, e
	}
	data := append(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: k})...)
	if e = atomicWrite(path, data); e != nil {
		return tls.Certificate{}, e
	}
	return tls.X509KeyPair(data, data)
}
func (s *receiver) listen() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.server != nil || s.state.Dir == "" {
		return nil
	}
	cert, e := loadTLS(filepath.Join(filepath.Dir(s.cfg), "receiver.pem"))
	if e != nil {
		return e
	}
	s.pin = digest(cert.Certificate[0])
	l, e := net.Listen("tcp4", ":"+port)
	if e != nil {
		return e
	}
	srv := &http.Server{Handler: s, ReadHeaderTimeout: 8 * time.Second, ReadTimeout: 75 * time.Second, IdleTimeout: 35 * time.Second, MaxHeaderBytes: 8192,
		TLSConfig: &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12}}
	s.server = srv
	go func() {
		if err := srv.ServeTLS(l, "", ""); err != nil && !errors.Is(err, http.ErrServerClosed) {
			s.mu.Lock()
			s.problem = "接收服务已停止，请重启"
			s.server = nil
			s.mu.Unlock()
		}
	}()
	go s.discover()
	return nil
}

// The discovery client already knows the fingerprint. Never send credentials on UDP.
func (s *receiver) discover() {
	c, e := net.ListenUDP("udp4", &net.UDPAddr{Port: 48621})
	if e != nil {
		return
	}
	defer c.Close()
	b := make([]byte, 128)
	for {
		n, addr, e := c.ReadFromUDP(b)
		if e != nil {
			return
		}
		if !addr.IP.IsPrivate() {
			continue
		}
		s.mu.Lock()
		ok := !s.state.Paused && string(b[:n]) == "GJ1 "+s.pin
		s.mu.Unlock()
		if ok {
			c.WriteToUDP([]byte("GJ1"), addr)
		}
	}
}
func fallbackIPs() []string {
	list := []string{}
	addrs, _ := net.InterfaceAddrs()
	for _, addr := range addrs {
		if n, ok := addr.(*net.IPNet); ok && n.IP.To4() != nil && n.IP.IsPrivate() {
			list = append(list, n.IP.String())
		}
	}
	return list
}

func reply(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}
func fail(w http.ResponseWriter, status int, msg string) {
	reply(w, status, map[string]string{"error": msg})
}
func decode(r *http.Request, out any) error {
	return json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(out)
}
func (s *receiver) pair(w http.ResponseWriter, r *http.Request) {
	var input struct{ Code, Name string }
	if decode(r, &input) != nil {
		fail(w, 400, "配对信息无效")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.state.Paused || s.code == "" || input.Code != s.code || time.Now().After(s.expires) || s.state.Dir == "" {
		fail(w, 403, "二维码无效或已过期")
		return
	}
	id, token := random(8), random(32)
	name := clean(input.Name, 24)
	if name == "" {
		name = "Android"
	}
	folder := "Phone-" + name + "-" + id
	p := Device{ID: id, Name: name, Folder: folder, Owner: s.pairOwner}
	key := digest([]byte(token))
	s.state.Phones[key] = p
	if e := s.save(); e != nil {
		delete(s.state.Phones, key)
		fail(w, 500, "无法保存配对")
		return
	}
	s.code = ""
	s.pairOwner = ""
	s.lastSeen[id] = time.Now().Unix()
	reply(w, 200, map[string]string{"token": token, "computer": s.host, "id": id})
}
func (s *receiver) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	addr, _, _ := net.SplitHostPort(r.RemoteAddr)
	ip := net.ParseIP(addr)
	if (!ip.IsPrivate() && !ip.IsLoopback()) || r.Method != "POST" || r.Header.Get("Origin") != "" {
		fail(w, 403, "仅允许局域网配对设备")
		return
	}
	if r.URL.Path == "/v1/pair" {
		s.pair(w, r)
		return
	}
	auth := r.Header.Get("Authorization")
	if len(auth) != 71 || auth[:7] != "Bearer " {
		fail(w, 401, "请重新配对")
		return
	}
	key := digest([]byte(auth[7:]))
	s.mu.Lock()
	p, ok := s.state.Phones[key]
	dir := s.state.Dir
	if !ok || dir == "" {
		s.mu.Unlock()
		fail(w, 401, "设备未配对")
		return
	}
	run := runID(r.Header.Get("X-Guijia-Run"))
	if s.log != nil && run != "" {
		switch r.URL.Path {
		case "/v1/start", "/v1/block", "/v1/commit", "/v1/proof", "/v1/finish":
			w = migrationWriter{w, s.log, p.ID, run}
		}
	}
	if s.state.Paused {
		s.mu.Unlock()
		fail(w, 503, "电脑已暂停接收")
		return
	}
	// Record a check-in even if the phone has nothing old enough to send.
	// Never write settings or scan the archive for this signal.
	if r.URL.Path == "/v1/status" || r.URL.Path == "/v1/start" || r.URL.Path == "/v1/finish" {
		s.lastSeen[p.ID] = time.Now().Unix()
	}
	if r.URL.Path == "/v1/status" {
		s.mu.Unlock()
		reply(w, 200, map[string]string{"computer": s.host})
		return
	}
	if r.URL.Path == "/v1/finish" {
		s.mu.Unlock()
		s.finish(w, r, key, run)
		return
	}
	if s.busy[key] || len(s.busy) >= 2 {
		s.mu.Unlock()
		fail(w, 429, "电脑繁忙，稍后重试")
		return
	}
	s.busy[key] = true
	s.mu.Unlock()
	defer func() { s.mu.Lock(); delete(s.busy, key); s.mu.Unlock() }()
	if r.URL.Path == "/v1/android" || r.URL.Path == "/v1/android/apk" {
		s.androidUpdate(w, r.URL.Path == "/v1/android/apk")
		return
	}
	if r.URL.Path == "/v1/start" {
		s.log.update(p.ID, run, nil)
	}
	if _, e := os.Stat(dir); e != nil {
		fail(w, 507, "请检查电脑归档盘")
		return
	}
	v, e := openVault(filepath.Join(dir, p.Folder))
	if e != nil {
		fail(w, 507, "无法打开电脑归档目录")
		return
	}
	defer v.close()
	var result Result
	var m Meta
	switch r.URL.Path {
	case "/v1/start", "/v1/proof":
		if decode(r, &m) != nil || !m.valid() {
			fail(w, 400, "归档信息无效")
			return
		}
		if r.URL.Path == "/v1/proof" {
			result = Result{Verified: v.proof(m), Hash: m.Hash}
			if !result.Verified {
				s.log.update(p.ID, run, func(v *Migration) { v.Errors++; v.Issue = "电脑原件复核未通过" })
			}
		} else {
			result, e = v.start(m)
		}
	case "/v1/block", "/v1/commit":
		m, e = v.pending(r.URL.Query().Get("hash"))
		if e != nil {
			break
		}
		if r.URL.Path == "/v1/block" {
			var offset int64
			offset, e = strconv.ParseInt(r.URL.Query().Get("offset"), 10, 64)
			if e != nil {
				e = errInvalid
				break
			}
			result, e = v.append(m, offset, r.Body, r.ContentLength)
		} else {
			result, e = v.commit(m)
			if result.Added {
				s.mu.Lock()
				p = s.state.Phones[key] // Keep a family label edited while the file was being written.
				p.received(run, m, time.Now().Unix())
				s.log.update(p.ID, run, func(v *Migration) { v.Count++; v.Bytes += m.Size })
				s.state.Phones[key] = p
				if s.save() != nil {
					s.problem = "归档完成，但统计写入失败"
				}
				s.mu.Unlock()
			}
		}
	default:
		fail(w, 404, "不支持的操作")
		return
	}
	if e != nil {
		switch e {
		case errFull:
			fail(w, 507, e.Error())
		case errInvalid:
			fail(w, 400, e.Error())
		case errMismatch, errConflict:
			fail(w, 409, e.Error())
		default:
			fail(w, 500, "传输中断，请检查电脑磁盘和网络")
		}
		return
	}
	reply(w, 200, result)
}
