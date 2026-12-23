package main

import (
	"bytes"
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestPhoneUpdate(t *testing.T) {
	s, err := newReceiver(t.TempDir(), "Test")
	must(t, err)
	s.state.Dir = t.TempDir()
	s.updates = t.TempDir()
	s.log = openJournal(t.TempDir())
	token := random(32)
	s.state.Phones[digest([]byte(token))] = Device{ID: "phone"}
	get := func(path, key string, status int) []byte {
		t.Helper()
		r := httptest.NewRequest("POST", "https://localhost/v1/android"+path, nil)
		r.RemoteAddr = "127.0.0.1:15000"
		r.Header.Set("Authorization", "Bearer "+key)
		w := httptest.NewRecorder()
		s.ServeHTTP(w, r)
		if w.Code != status {
			t.Fatalf("%s expected %d, got %d", path, status, w.Code)
		}
		return w.Body.Bytes()
	}
	data := []byte("test package")
	info := androidVersion{Code: 3, Version: "0.2.3-preview", Size: int64(len(data)), Hash: digest(data)}
	save := func() {
		b, e := json.Marshal(info)
		must(t, e)
		must(t, os.WriteFile(filepath.Join(s.updates, "GuiJia-update.json"), b, 0600))
	}
	get("", token, 404)
	save()
	path := filepath.Join(s.updates, "GuiJia-"+info.Version+".apk")
	must(t, os.WriteFile(path, data, 0600))
	get("/apk", random(32), 401)
	if !bytes.Equal(get("/apk", token, 200), data) {
		t.Fatal("package mismatch")
	}
	var got androidVersion
	must(t, json.Unmarshal(get("", token, 200), &got))
	if got != info {
		t.Fatal("metadata mismatch")
	}
	s.state.Paused = true
	get("/apk", token, 503)
	s.state.Paused = false
	info.Hash = strings.Repeat("0", 64)
	save()
	get("/apk", token, 404)
	info.Version = "../secret"
	save()
	get("", token, 404)
	if len(s.log.report("phone").Rows) > 0 || len(s.lastSeen) > 0 {
		t.Fatal("update counted as archive")
	}
}
