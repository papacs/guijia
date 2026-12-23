package main

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"
)

const (
	journalAge   = 62 * 24 * time.Hour
	journalLimit = 8192
)

// One entry per device and phone-generated job. No filenames, IPs, hashes,
// request bodies or credentials. A missing finish does not prove failure.
type Migration struct {
	Device, Run                string
	Start, End                 int64 // first and last transfer events on the receiver, Unix milliseconds
	Count, Bytes, Moved, Freed int64
	Finished                   bool
	Errors                     int
	Issue                      string
}

type MigrationReport struct {
	Rows    []Migration
	Warning string
}

type journal struct {
	mu, writing            sync.Mutex
	path                   string
	rows                   map[string]Migration
	dirty, blocked, urgent bool
	warning                string
	timer                  *time.Timer
}

func openJournal(home string) *journal {
	j := &journal{path: filepath.Join(home, "migration-log.json"), rows: make(map[string]Migration)}
	info, err := os.Lstat(j.path)
	if os.IsNotExist(err) {
		return j
	}
	var rows []Migration
	if err == nil && info.Mode().IsRegular() && info.Size() <= 4<<20 {
		data, e := os.ReadFile(j.path)
		if e == nil && json.Unmarshal(data, &rows) == nil {
			for _, m := range rows {
				if m.Device != "" && runID(m.Run) != "" {
					j.rows[m.Device+":"+m.Run] = m
				}
			}
			j.prune(time.Now())
			if j.dirty {
				j.schedule(true)
			}
			return j
		}
	}
	// Don't overwrite a damaged log. Archiving is independent of diagnostics.
	j.blocked = true
	j.warning = "原日志无法读取，已保留原文件。本次新日志仅在内存中可见。"
	return j
}

func (j *journal) prune(now time.Time) {
	cutoff := now.Add(-journalAge).UnixMilli()
	for k, v := range j.rows {
		if v.End < cutoff {
			delete(j.rows, k)
			j.dirty = true
		}
	}
	if len(j.rows) > journalLimit {
		all := j.list("")
		for _, v := range all[journalLimit:] {
			delete(j.rows, v.Device+":"+v.Run)
		}
		j.dirty = true
	}
}
func (j *journal) list(device string) []Migration {
	rows := []Migration{}
	for _, m := range j.rows {
		if device == "" || m.Device == device {
			rows = append(rows, m)
		}
	}
	sort.Slice(rows, func(i, k int) bool { return rows[i].End > rows[k].End })
	return rows
}

func (j *journal) report(device string) MigrationReport {
	if j == nil || device == "" {
		return MigrationReport{Rows: []Migration{}}
	}
	j.mu.Lock()
	defer j.mu.Unlock()
	j.prune(time.Now())
	if j.dirty {
		j.schedule(false)
	}
	return MigrationReport{Rows: j.list(device), Warning: j.warning}
}

// Coalesce progress. No writes on idle check-ins or individual data blocks.
// Finishing or seeing an error advances the next checkpoint.
func (j *journal) schedule(soon bool) {
	if j.blocked {
		return
	}
	if j.timer != nil {
		if soon && !j.urgent {
			j.urgent = true
			j.timer.Reset(time.Second)
		}
		return
	}
	delay := 12 * time.Second
	if soon {
		delay = time.Second
	}
	j.urgent = soon
	j.timer = time.AfterFunc(delay, j.flush)
}
func (j *journal) flush() {
	j.writing.Lock()
	defer j.writing.Unlock()
	j.mu.Lock()
	if j.timer != nil {
		j.timer.Stop()
		j.timer = nil
	}
	j.prune(time.Now())
	if j.blocked || !j.dirty {
		j.mu.Unlock()
		return
	}
	rows := j.list("")
	j.dirty = false
	j.mu.Unlock()
	data, err := json.Marshal(rows)
	if err == nil {
		err = atomicWrite(j.path, data)
	}
	j.mu.Lock()
	defer j.mu.Unlock()
	if err != nil {
		j.dirty = true
		j.warning = "日志保存失败，请检查系统盘。归档仍可继续。"
	} else {
		j.warning = ""
	}
}

func (j *journal) update(device, run string, change func(*Migration)) {
	if j == nil || device == "" || run == "" {
		return
	}
	j.mu.Lock()
	defer j.mu.Unlock()
	key := device + ":" + run
	now := time.Now()
	m, exists := j.rows[key]
	previousErrors := m.Errors
	if !exists {
		m = Migration{Device: device, Run: run, Start: now.UnixMilli()}
	}
	if change != nil {
		change(&m)
	} else if exists {
		return
	}
	m.End = now.UnixMilli()
	j.rows[key] = m
	if !exists {
		j.prune(now)
	}
	j.dirty = true
	j.schedule(!exists || m.Finished || m.Errors != previousErrors)
}

// Expire old records on machines that stay on even if phones stop sending.
func (j *journal) maintain(stop <-chan struct{}) {
	ticker := time.NewTicker(24 * time.Hour)
	defer ticker.Stop()
	for {
		select {
		case <-ticker.C:
			j.flush()
		case <-stop:
			return
		}
	}
}

// Intercept only responses to authenticated migration requests. Never copy
// a server error string into the log; it could contain private information.
type migrationWriter struct {
	http.ResponseWriter
	j           *journal
	device, run string
}

func (w migrationWriter) WriteHeader(status int) {
	if status >= 400 {
		var issue string
		switch status {
		case 400:
			issue = "请求信息无效"
		case 403, 503:
			issue = "接收已暂停或停止"
		case 409:
			issue = "进度冲突或文件校验失败"
		case 429:
			issue = "接收端繁忙"
		case 507:
			issue = "归档盘不可用或空间不足"
		default:
			issue = "传输或写盘异常"
		}
		w.j.update(w.device, w.run, func(m *Migration) { m.Errors++; m.Issue = issue })
	}
	w.ResponseWriter.WriteHeader(status)
}
