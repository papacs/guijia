package main

import (
	"context"
	"errors"
	"io"
	"io/fs"
	"net/rpc"
	"net/rpc/jsonrpc"
	"os"
	"strconv"

	"github.com/wailsapp/wails/v2"
	"github.com/wailsapp/wails/v2/pkg/options"
	"github.com/wailsapp/wails/v2/pkg/options/assetserver"
	w "github.com/wailsapp/wails/v2/pkg/runtime"
)

// The UI and receiver share only two anonymous pipes inherited at launch.
// There is no listening admin port. Only this small command set is exposed.
type duplex struct {
	io.ReadCloser
	io.WriteCloser
}

func (d duplex) Close() error { return errors.Join(d.ReadCloser.Close(), d.WriteCloser.Close()) }

type panelService struct {
	app  *App
	show chan struct{}
	gone chan struct{}
	done chan struct{}
}

func newPanelService(app *App) *panelService {
	return &panelService{app: app, show: make(chan struct{}, 1), gone: make(chan struct{}), done: make(chan struct{})}
}

func (p *panelService) serve(pipe io.ReadWriteCloser) {
	defer close(p.done)
	defer p.app.CancelQR()
	server := rpc.NewServer()
	if err := server.RegisterName("Tray", p); err != nil {
		pipe.Close()
		return
	}
	server.ServeCodec(jsonrpc.NewServerCodec(pipe))
}
func (p *panelService) State(_ bool, out *Summary) error {
	*out = p.app.State()
	return nil
}
func (p *panelService) Report(device string, out *MigrationReport) error {
	*out = p.app.r.log.report(device)
	return nil
}
func (p *panelService) Archive(_ bool, out *[]LegacyGroup) error {
	list, e := p.app.LocalArchive()
	if list == nil {
		list = []LegacyGroup{}
	}
	*out = list
	return e
}

// One blocking wait, so there are no periodic wake-ups for window activation.
func (p *panelService) Wait(_ bool, out *bool) error {
	select {
	case <-p.show:
		*out = true
	case <-p.gone:
		*out = false
	}
	return nil
}

type PanelRequest struct{ Action, Value, Member string }

func (p *panelService) Action(q PanelRequest, out *string) error {
	a := p.app
	switch q.Action {
	case "dir":
		return a.setDir(q.Value)
	case "folder":
		return a.OpenDevice(q.Value)
	case "history":
		return a.OpenHistory(q.Value)
	case "rename":
		return a.Rename(q.Member, q.Value)
	case "revoke":
		return a.Revoke(q.Member)
	case "qr":
		text, e := a.QR(q.Value, q.Member)
		*out = text
		return e
	case "cancel":
		a.CancelQR()
		return nil
	case "pause", "login":
		flag, e := strconv.ParseBool(q.Value)
		if e != nil {
			return e
		}
		if q.Action == "login" {
			return a.Login(flag)
		}
		return a.Pause(flag)
	}
	return errors.New("未知操作")
}

// Only this object is bound to the WebView. The child never reads or rewrites configuration.
type Panel struct {
	ctx    context.Context
	client *rpc.Client
}

func (p *Panel) State() (Summary, error) {
	var s Summary
	e := p.client.Call("Tray.State", true, &s)
	return s, e
}
func (p *Panel) MigrationLog(device string) (MigrationReport, error) {
	var out MigrationReport
	err := p.client.Call("Tray.Report", device, &out)
	return out, err
}
func (p *Panel) LocalArchive() ([]LegacyGroup, error) {
	var list []LegacyGroup
	e := p.client.Call("Tray.Archive", true, &list)
	return list, e
}
func (p *Panel) call(action, value, member string) error {
	var ignored string
	return p.client.Call("Tray.Action", PanelRequest{action, value, member}, &ignored)
}
func (p *Panel) Pick() error {
	dir, e := w.OpenDirectoryDialog(p.ctx, w.OpenDialogOptions{Title: "选择用于保存归档的本机文件夹", CanCreateDirectories: true})
	if e != nil || dir == "" {
		return e
	}
	return p.call("dir", dir, "")
}
func (p *Panel) Open() error                  { return p.OpenDevice("") }
func (p *Panel) OpenDevice(id string) error   { return p.call("folder", id, "") }
func (p *Panel) OpenHistory(id string) error  { return p.call("history", id, "") }
func (p *Panel) Rename(id, name string) error { return p.call("rename", name, id) }
func (p *Panel) Revoke(id string) error       { return p.call("revoke", "", id) }
func (p *Panel) Login(v bool) error           { return p.call("login", strconv.FormatBool(v), "") }
func (p *Panel) Pause(v bool) error           { return p.call("pause", strconv.FormatBool(v), "") }
func (p *Panel) CancelQR() error              { return p.call("cancel", "", "") }
func (p *Panel) QR(ip, owner string) (string, error) {
	var value string
	e := p.client.Call("Tray.Action", PanelRequest{"qr", ip, owner}, &value)
	return value, e
}

func (p *Panel) listen(ctx context.Context) {
	for {
		var show bool
		e := p.client.Call("Tray.Wait", true, &show)
		if ctx.Err() != nil {
			return
		}
		if e != nil || !show {
			w.Quit(ctx)
			return
		}
		w.WindowUnminimise(ctx)
		w.WindowShow(ctx)
	}
}

func runPanel(customize func(*options.App)) error {
	// A double-click of the main executable cannot accidentally enter the child code path.
	for _, f := range []*os.File{os.Stdin, os.Stdout} {
		if st, e := f.Stat(); e != nil || st.Mode()&os.ModeNamedPipe == 0 {
			return errors.New("请从系统托盘打开归家")
		}
	}
	pipe := duplex{os.Stdin, os.Stdout}
	os.Stdout = os.Stderr // keep any UI logs off the command pipe
	p := &Panel{client: jsonrpc.NewClient(pipe)}
	defer p.client.Close()
	assets, err := fs.Sub(web, "web")
	if err != nil {
		return err
	}
	opts := &options.App{
		Title: "归家 · 家庭归档", Width: 1000, Height: 728, MinWidth: 805, MinHeight: 630,
		BackgroundColour: options.NewRGB(246, 247, 243),
		AssetServer:      &assetserver.Options{Assets: assets},
		OnStartup:        func(ctx context.Context) { p.ctx = ctx },
		OnDomReady:       func(ctx context.Context) { go p.listen(ctx) },
		Bind:             []interface{}{p},
	}
	if customize != nil {
		customize(opts)
	}
	return wails.Run(opts)
}
