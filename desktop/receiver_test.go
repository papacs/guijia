package main

import (
	"bytes"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func demo(data string) Meta {
	return Meta{digest([]byte(data)), int64(len(data)), "旅行.jpg", "Camera", time.Date(2023, 4, 1, 11, 30, 0, 0, time.Local).UnixMilli()}
}
func must(t *testing.T, e error) {
	t.Helper()
	if e != nil {
		t.Fatal(e)
	}
}
func testVault(t *testing.T) *Vault {
	t.Helper()
	v, e := openVault(t.TempDir())
	must(t, e)
	t.Cleanup(v.close)
	return v
}
func TestStorageGuard(t *testing.T) {
	v := testVault(t)
	m := demo("hello")
	for _, s := range []string{"../hello.jpg", "C:\\doc.jpg", ".hidden.jpg", "bad\n.mp4", "a.txt", "file.mp4.exe", "a.jpg:stream", "a\u202eexe.jpg"} {
		a := m
		a.Name = s
		if _, e := v.start(a); e != errInvalid {
			t.Errorf("accepted %q", s)
		}
	}
	bad := m
	bad.Hash = "../../file"
	if bad.valid() {
		t.Fatal("accepted invalid digest")
	}
	v.space = func(string) uint64 { return reserve + 4 }
	if _, e := v.start(m); e != errFull {
		t.Fatal("not enough space")
	}
	if _, e := v.append(m, 0, strings.NewReader("hello"), 5); e != errFull {
		t.Fatal("lost reserve")
	}
	if _, e := v.append(m, 0, strings.NewReader("hello"), chunkSize+1); e != errInvalid {
		t.Fatal("block limit")
	}
}

func TestBrokenStreamAndMismatch(t *testing.T) {
	v := testVault(t)
	m := demo("abcde")
	_, e := v.start(m)
	must(t, e)
	if _, e = v.append(m, 0, strings.NewReader("abc"), 5); e == nil {
		t.Fatal("accepted short read")
	}
	r, e := v.start(m)
	must(t, e)
	if r.Offset != 0 {
		t.Fatal(r)
	}
	_, e = v.append(m, 0, strings.NewReader("wrong"), 5)
	must(t, e)
	if _, e = v.commit(m); e != errMismatch {
		t.Fatal(e)
	}
	if v.proof(m) {
		t.Fatal("false receipt")
	}
	if _, e = v.root.Stat(m.destination()); !os.IsNotExist(e) {
		t.Fatal("published corrupt data")
	}
}
func TestInterruptedPublish(t *testing.T) {
	v := testVault(t)
	m := demo("abcde")
	must(t, v.root.WriteFile("saved.jpg", []byte("abc"), 0600))
	if e := v.root.Link("saved.jpg", tmp(m.Hash)); e != nil {
		t.Skip("no hard links on test volume")
	}
	if _, e := v.append(m, 3, strings.NewReader("de"), 2); e != errConflict {
		t.Fatal(e)
	}
	b, e := v.root.ReadFile("saved.jpg")
	must(t, e)
	if string(b) != "abc" {
		t.Fatal("mutated published file")
	}
}
func TestCollision(t *testing.T) {
	v := testVault(t)
	for _, text := range []string{"one", "two"} {
		m := demo(text)
		_, e := v.start(m)
		must(t, e)
		_, e = v.append(m, 0, strings.NewReader(text), m.Size)
		must(t, e)
		r, e := v.commit(m)
		must(t, e)
		if !r.Added || !r.Verified {
			t.Fatal(r)
		}
	}
	if !v.proof(demo("one")) || !v.proof(demo("two")) {
		t.Fatal("lost original")
	}
	b, e := v.root.ReadFile(demo("one").destination())
	must(t, e)
	if string(b) != "one" {
		t.Fatal("overwrote first file")
	}
}

func TestHTTPSArchive(t *testing.T) {
	home := t.TempDir()
	s, e := newReceiver(home, "Home")
	must(t, e)
	s.log = openJournal(home)
	defer s.log.flush()
	s.state.Dir = t.TempDir()
	app := App{r: s}
	cert, e := loadTLS(filepath.Join(home, "receiver.pem"))
	must(t, e)
	srv := httptest.NewUnstartedServer(s)
	srv.TLS = &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12}
	srv.StartTLS()
	defer srv.Close()
	pin := digest(cert.Certificate[0])
	client := srv.Client()
	// Dial loopback with the exact self-signed leaf pinned by the pairing QR.
	client.Transport.(*http.Transport).TLSClientConfig = &tls.Config{InsecureSkipVerify: true, VerifyConnection: func(c tls.ConnectionState) error {
		if digest(c.PeerCertificates[0].Raw) != pin {
			return fmt.Errorf("wrong leaf")
		}
		return nil
	}}
	post := func(path, token string, input any, code int, out any) {
		t.Helper()
		b, ok := input.([]byte)
		if !ok {
			var err error
			b, err = json.Marshal(input)
			must(t, err)
		}
		req, err := http.NewRequest("POST", srv.URL+"/v1/"+path, bytes.NewReader(b))
		must(t, err)
		req.Header.Set("X-Guijia-Run", "2eb332ed-bd87-43f9-b18e-6754ce08e4ce")
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		res, err := client.Do(req)
		must(t, err)
		defer res.Body.Close()
		payload, err := io.ReadAll(res.Body)
		must(t, err)
		if res.StatusCode != code {
			t.Fatalf("%s status %d, expected %d, %s", path, res.StatusCode, code, payload)
		}
		if out != nil {
			must(t, json.Unmarshal(payload, out))
		}
	}
	type peer struct{ Token, ID string }
	pair := func() peer {
		s.mu.Lock()
		s.code = random(24)
		s.expires = time.Now().Add(time.Minute)
		input := map[string]string{"code": s.code, "name": "Android"}
		s.mu.Unlock()
		var p peer
		post("pair", "", input, 200, &p)
		post("pair", "", input, 403, nil)
		return p
	}
	s.code = random(24)
	s.expires = time.Now().Add(-time.Minute)
	post("pair", "", map[string]string{"Code": s.code}, 403, nil)
	p := pair()
	post("status", p.Token, nil, 200, nil)
	if len(s.log.report(p.ID).Rows) != 0 {
		t.Fatal("empty check-in creates migration")
	}
	if app.State().LastSeen[p.ID] == 0 {
		t.Fatal("missing phone contact")
	}
	s.mu.Lock()
	s.pairOwner = p.ID
	s.mu.Unlock()
	q := pair()
	s.mu.Lock()
	qDevice := s.state.Phones[digest([]byte(q.Token))]
	s.mu.Unlock()
	if qDevice.Owner != p.ID || qDevice.ID == p.ID {
		t.Fatal("family pairing failed")
	}
	m := demo("abcdefg")
	post("start", "", m, 401, nil)
	post("start", random(32), m, 401, nil)
	post("start", p.Token, m, 200, nil)
	path := "block?hash=" + m.Hash + "&offset="
	post(path+"0", p.Token, []byte("abc"), 200, nil)
	post(path+"0", p.Token, []byte("abc"), 409, nil)
	post("commit?hash="+m.Hash, p.Token, nil, 409, nil)
	var r Result
	post("start", p.Token, m, 200, &r)
	if r.Offset != 3 {
		t.Fatal(r)
	}
	post(path+"3", p.Token, []byte("defg"), 200, nil)
	post("commit?hash="+m.Hash, p.Token, nil, 200, &r)
	if !r.Verified || r.Hash != m.Hash || !r.Added {
		t.Fatal(r)
	}
	post("start", p.Token, m, 200, &r)
	if !r.Verified || r.Added {
		t.Fatal(r)
	}
	post("proof", q.Token, m, 200, &r)
	if r.Verified {
		t.Fatal("leaked between devices")
	}
	post("proof", p.Token, m, 200, &r)
	if !r.Verified {
		t.Fatal(r)
	}
	for range 2 {
		post("finish", p.Token, map[string]int64{"Moved": 1, "Freed": m.Size}, 200, nil)
	}
	post("finish", p.Token, map[string]int64{"Moved": -1}, 400, nil)
	s.log.flush()
	saved := openJournal(home)
	rows := saved.report(p.ID).Rows
	if len(rows) != 1 || rows[0].Count != 1 || rows[0].Bytes != 7 || !rows[0].Finished || rows[0].Moved != 1 || rows[0].Freed != 7 || rows[0].Errors != 3 || rows[0].End < rows[0].Start {
		t.Fatalf("incorrect journal after interruption, resume and retry: %+v", rows)
	}
	if other := saved.report(q.ID).Rows; len(other) != 1 || other[0].Finished || other[0].Count != 0 || other[0].Errors != 1 {
		t.Fatal("wrong device", other)
	}
	logData, e := os.ReadFile(saved.path)
	must(t, e)
	for _, secret := range []string{p.Token, q.Token, m.Name, m.Hash, s.state.Dir, "127.0.0.1"} {
		if secret != "" && bytes.Contains(logData, []byte(secret)) {
			t.Fatal("sensitive content logged")
		}
	}
	s.mu.Lock()
	phone := s.state.Phones[digest([]byte(p.Token))]
	s.mu.Unlock()
	if len(phone.Recent) != 1 || phone.Recent[0].Freed != m.Size || phone.Recent[0].Count != 1 || phone.Latest != m.Modified {
		t.Fatal("wrong totals", phone)
	}
	if phone.Count != 1 || phone.Bytes != 7 {
		t.Fatal(phone)
	}
	must(t, os.WriteFile(filepath.Join(s.state.Dir, phone.Folder, m.destination()), []byte("altered"), 0600))
	post("proof", p.Token, m, 200, &r)
	if r.Verified {
		t.Fatal("stale proof")
	}
	must(t, app.Pause(true))
	post("status", p.Token, nil, 503, nil)
	must(t, app.Pause(false))
	must(t, app.Revoke(p.ID))
	if app.State().LastSeen[p.ID] != 0 {
		t.Fatal("retired phone still shown as active")
	}
	post("status", p.Token, nil, 401, nil)
	post("status", q.Token, nil, 200, nil)
	must(t, app.Rename(p.ID, "家人"))
	restart, err := newReceiver(home, "Home")
	must(t, err)
	root := restart.state.Retired[p.ID]
	if !root.Revoked || root.Count != 1 || root.Alias != "家人" || len(root.Recent) != 1 || len(restart.devices()) != 2 {
		t.Fatal("revoke lost family records")
	}
	if _, exists := restart.state.Phones[digest([]byte(p.Token))]; exists {
		t.Fatal("retired credential restored")
	}
	cfg, e := os.ReadFile(s.cfg)
	must(t, e)
	if bytes.Contains(cfg, []byte(q.Token)) {
		t.Fatal("plain bearer persisted")
	}
}
