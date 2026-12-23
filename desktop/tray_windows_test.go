package main

import (
	"net"
	"net/rpc/jsonrpc"
	"testing"
	"time"

	"golang.org/x/sys/windows"
)

func TestSilentLogin(t *testing.T) {
	name := instanceName + "-test-" + random(8)
	first, err := claimInstance(name, true)
	must(t, err)
	if first == 0 {
		t.Fatal("no primary instance")
	}
	defer windows.CloseHandle(first)
	wait := func(want uint32) {
		t.Helper()
		got, err := windows.WaitForSingleObject(first, 0)
		must(t, err)
		if got != want {
			t.Fatalf("activation %v, want %v", got, want)
		}
	}
	wait(uint32(windows.WAIT_TIMEOUT))
	for _, silent := range []bool{true, false, true} {
		other, err := claimInstance(name, silent)
		must(t, err)
		if other != 0 {
			t.Fatal("second receiver")
		}
		if !silent {
			wait(windows.WAIT_OBJECT_0)
		}
		wait(uint32(windows.WAIT_TIMEOUT))
	}
	manual, err := claimInstance(name+"-first", false)
	must(t, err)
	defer windows.CloseHandle(manual)
	status, err := windows.WaitForSingleObject(manual, 0)
	must(t, err)
	if status != windows.WAIT_OBJECT_0 {
		t.Fatal("manual launch suppressed")
	}
}

func TestPanelLifecycle(t *testing.T) {
	home := t.TempDir()
	r, err := newReceiver(home, "Demo")
	must(t, err)
	r.state.Phones["key"] = Device{ID: "id", Name: "Demo"}
	r.log = openJournal(home)
	defer r.log.flush()
	a := &App{r: r}
	for range 2 {
		server, client := net.Pipe()
		svc := newPanelService(a)
		go svc.serve(server)
		p := &Panel{client: jsonrpc.NewClient(client)}
		var show bool
		call := p.client.Go("Tray.Wait", true, &show, nil)
		s, e := p.State()
		must(t, e)
		if s.Name != "Demo" || len(s.Phones) != 1 {
			t.Fatal(s)
		}
		must(t, p.Rename("id", "家人"))
		if p.Rename("id", "invalid/name") == nil {
			t.Fatal("lost error")
		}
		rows, e := p.LocalArchive()
		must(t, e)
		if len(rows) != 0 {
			t.Fatal(rows)
		}
		_, e = p.MigrationLog("id")
		must(t, e)
		svc.show <- struct{}{}
		must(t, (<-call.Done).Error)
		if !show {
			t.Fatal("did not activate")
		}
		r.mu.Lock()
		r.code = "temporary"
		r.mu.Unlock()
		p.client.Close()
		close(svc.gone)
		select {
		case <-svc.done:
		case <-time.After(3 * time.Second):
			t.Fatal("panel stuck")
		}
		if r.code != "" || a.State().Phones[0].Alias != "家人" {
			t.Fatal("stale QR or settings lost")
		}
	}
}
