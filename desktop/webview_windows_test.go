//go:build webview

package main

import (
	"bytes"
	"context"
	"os"
	"os/exec"
	"runtime"
	"testing"
	"time"

	"github.com/wailsapp/wails/v2/pkg/options"
	win "github.com/wailsapp/wails/v2/pkg/options/windows"
	w "github.com/wailsapp/wails/v2/pkg/runtime"
)

// This optional native smoke test never listens on a LAN interface or creates a pairing code.
func TestNativeView(t *testing.T) {
	if os.Getenv("GUIJIA_TEST_CHILD") != "1" {
		r, e := newReceiver(t.TempDir(), "Demo")
		must(t, e)
		ctx, cancel := context.WithTimeout(context.Background(), 48*time.Second)
		defer cancel()
		cmd := exec.CommandContext(ctx, os.Args[0], "-test.run=^TestNativeView$")
		cmd.Env = append(os.Environ(), "GUIJIA_TEST_CHILD=1")
		var diagnostic bytes.Buffer
		cmd.Stderr = &diagnostic
		service, err := startPanel(&App{r: r}, cmd)
		must(t, err)
		<-service.gone
		if !cmd.ProcessState.Success() {
			t.Fatalf("WebView child: %s", diagnostic.String())
		}
		select {
		case <-service.done:
		case <-time.After(3 * time.Second):
			t.Fatal("panel did not disconnect")
		}
		if !r.state.Paused {
			t.Fatal("missing action from native panel")
		}
		return
	}
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	done := make(chan bool, 1)
	err := runPanel(func(opts *options.App) {
		opts.StartHidden = true
		opts.Windows = &win.Options{WebviewUserDataPath: t.TempDir()}
		start, ready := opts.OnStartup, opts.OnDomReady
		opts.OnStartup = func(ctx context.Context) {
			start(ctx)
			w.EventsOnce(ctx, "gui-smoke", func(data ...interface{}) {
				done <- len(data) > 0 && data[0] == true
				w.Quit(ctx)
			})
			go func() {
				select {
				case <-ctx.Done():
					return
				case <-time.After(30 * time.Second):
					w.Quit(ctx)
				}
			}()
		}
		opts.OnDomReady = func(ctx context.Context) {
			ready(ctx)
			w.WindowExecJS(ctx, `(async()=>{
               for(let i=0;i<60;i++){
                  if(document.getElementById('host')?.textContent==='Demo')break;
                  await new Promise(resolve=>setTimeout(resolve,100));
               }
               const host=document.getElementById('host');
               const hero=document.querySelector('.hero');
               await window.go.main.Panel.Pause(true);
               window.runtime.EventsEmit('gui-smoke',
                   host?.textContent==='Demo' && document.getElementById('title')?.textContent==='给照片安个家'
                   && getComputedStyle(hero).borderRadius==='22px');
            })()`)
		}
	})
	must(t, err)
	// WebView2's helper processes release their profile shortly after the window exits.
	time.Sleep(4 * time.Second)
	select {
	case ok := <-done:
		if !ok {
			t.Fatal("view did not render the native state or styles")
		}
	default:
		t.Fatal("no response from WebView")
	}
}
