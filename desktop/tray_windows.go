package main

import (
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"syscall"

	"github.com/getlantern/systray"
	"golang.org/x/sys/windows"
)

const instanceName = `Local\GuiJia-activation-eb5244bd-766a-4674-8cc9-6c00a947449c`

// The first process owns this auto-reset event. Only a manual launch signals it.
// There is no polling and a second login invocation never opens the panel.
func claimInstance(name string, silent bool) (windows.Handle, error) {
	h, err := windows.CreateEvent(nil, 0, 0, windows.StringToUTF16Ptr(name))
	if err != nil && !errors.Is(err, windows.ERROR_ALREADY_EXISTS) {
		return 0, err
	}
	first := err == nil
	if !silent {
		err = windows.SetEvent(h)
	} else {
		err = nil
	}
	if !first || err != nil {
		windows.CloseHandle(h)
		return 0, err
	}
	return h, nil
}

func startPanel(app *App, cmd *exec.Cmd) (*panelService, error) {
	in, err := cmd.StdinPipe()
	if err != nil {
		return nil, err
	}
	out, err := cmd.StdoutPipe()
	if err != nil {
		in.Close()
		return nil, err
	}
	pipe := duplex{out, in}
	if err = cmd.Start(); err != nil {
		pipe.Close()
		return nil, err
	}
	service := newPanelService(app)
	go service.serve(pipe)
	go func() {
		_ = cmd.Wait()
		close(service.gone)
	}()
	return service, nil
}

func alert(text string) {
	windows.MessageBox(0, windows.StringToUTF16Ptr(text), windows.StringToUTF16Ptr("归家"), 0)
}

func (a *App) tray(event windows.Handle) {
	activate := make(chan struct{}, 1)
	quitting, stopped := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(stopped)
		for {
			status, err := windows.WaitForSingleObject(event, windows.INFINITE)
			if err != nil || status != windows.WAIT_OBJECT_0 {
				return
			}
			select {
			case <-quitting:
				return
			default:
			}
			select {
			case activate <- struct{}{}:
			default:
			}
		}
	}()
	systray.Run(func() {
		systray.SetIcon(icon)
		systray.SetTooltip("归家 · 右键打开接收端")
		show := systray.AddMenuItem("打开归家", "")
		folder := systray.AddMenuItem("打开归档目录", "")
		systray.AddSeparator()
		quit := systray.AddMenuItem("退出归家", "")
		var current *panelService
		openWindow := func() {
			if current != nil {
				select {
				case <-current.done:
					current = nil
				default:
					select {
					case current.show <- struct{}{}:
					default:
					}
					return
				}
			}
			exe, err := os.Executable()
			if err == nil {
				cmd := exec.Command(exe, "--panel")
				cmd.SysProcAttr = &syscall.SysProcAttr{CreationFlags: windows.NORMAL_PRIORITY_CLASS}
				current, err = startPanel(a, cmd)
			}
			if err != nil {
				alert("无法打开管理窗口，请检查归家程序是否可用")
			}
		}
		for {
			select {
			case <-show.ClickedCh:
				openWindow()
			case <-activate:
				openWindow()
			case <-folder.ClickedCh:
				if a.Open() != nil {
					openWindow()
				}
			case <-quit.ClickedCh:
				systray.Quit()
				return
			}
		}
	}, nil)
	close(quitting)
	if windows.SetEvent(event) == nil {
		<-stopped
	}
}

func main() {
	runtime.GOMAXPROCS(2)
	mode := ""
	if len(os.Args) > 1 {
		mode = os.Args[1]
	}
	if mode == "--panel" {
		if err := runPanel(nil); err != nil {
			alert(err.Error())
		}
		return
	}
	silent := mode == "--tray"
	event, err := claimInstance(instanceName, silent)
	if err != nil {
		if !silent {
			alert("无法启动归家，请检查登录会话")
		}
		return
	}
	if event == 0 {
		return
	}
	defer windows.CloseHandle(event)
	_ = windows.SetPriorityClass(windows.CurrentProcess(), windows.BELOW_NORMAL_PRIORITY_CLASS)
	host, _ := os.Hostname()
	home, err := os.UserCacheDir()
	if err != nil {
		if !silent {
			alert("找不到本机配置目录")
		}
		return
	}
	r, err := newReceiver(filepath.Join(home, "GuiJia"), host)
	if err != nil {
		if !silent {
			alert("无法读取本地配置，请检查 %LOCALAPPDATA%\\GuiJia")
		}
		return
	}
	if exe, err := os.Executable(); err == nil {
		r.updates = filepath.Dir(exe)
	}
	r.log = openJournal(filepath.Dir(r.cfg))
	defer r.log.flush()
	end := make(chan struct{})
	defer close(end)
	go r.log.maintain(end)
	if err = r.listen(); err != nil {
		r.mu.Lock()
		r.problem = "无法监听 48621 端口，请检查占用后重新选择目录"
		r.mu.Unlock()
	}
	app := &App{r: r}
	app.tray(event)
	r.mu.Lock()
	srv := r.server
	r.mu.Unlock()
	if srv != nil {
		stop(srv)
	}
}
