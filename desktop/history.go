package main

import (
	"net/http"
	"regexp"
	"time"
)

const historyDepth = 12

var uuidPattern = regexp.MustCompile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

func runID(raw string) string {
	if uuidPattern.MatchString(raw) {
		return raw
	}
	return ""
}

// Receive times are seconds, media modification times are milliseconds.
type Batch struct {
	Run                                        string
	Start, End, Count, Bytes, Earliest, Latest int64
	Moved, Freed                               int64
}

func extend(min, max *int64, millis int64) {
	if *min == 0 || millis < *min {
		*min = millis
	}
	if millis > *max {
		*max = millis
	}
}

// Copy on write: the view may still be serializing the previous slice on another thread.
func (p *Device) batch(run string, now int64) *Batch {
	current := Batch{Run: run, Start: now}
	next := make([]Batch, 1, historyDepth)
	for _, b := range p.Recent {
		if b.Run == run && (run != "" || now-b.End < 900 && current.Start == now) {
			current = b
			continue
		}
		if len(next) < historyDepth {
			next = append(next, b)
		}
	}
	current.End = now
	next[0] = current
	p.Recent = next
	return &p.Recent[0]
}

func (p *Device) received(run string, m Meta, now int64) {
	p.Count++
	p.Bytes += m.Size
	p.Last = now
	extend(&p.Earliest, &p.Latest, m.Modified)
	b := p.batch(run, now)
	b.Count++
	b.Bytes += m.Size
	extend(&b.Earliest, &b.Latest, m.Modified)
}

// This is a phone-reported statistic. Only commit can increment received counts.
func (s *receiver) finish(w http.ResponseWriter, r *http.Request, key, run string) {
	var v struct{ Moved, Freed int64 }
	if run == "" || decode(r, &v) != nil || v.Moved < 0 || v.Moved > 10000000 || v.Freed < 0 || v.Freed > 1<<54 || (v.Moved == 0) != (v.Freed == 0) {
		fail(w, 400, "统计信息无效")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	p, ok := s.state.Phones[key]
	if !ok || s.state.Paused {
		fail(w, 403, "接收已停止")
		return
	}
	if v.Moved > 0 {
		old := p
		now := time.Now().Unix()
		b := p.batch(run, now)
		b.Moved = v.Moved
		b.Freed = v.Freed
		p.Last = now
		s.state.Phones[key] = p
		if s.save() != nil {
			s.state.Phones[key] = old
			fail(w, 500, "保存统计失败")
			return
		}
	}
	s.log.update(p.ID, run, func(row *Migration) {
		row.Finished = true
		row.Moved = v.Moved
		row.Freed = v.Freed
	})
	reply(w, 200, struct{}{})
}

func (s *receiver) devices() []Device {
	list := make([]Device, 0, len(s.state.Phones)+len(s.state.Retired))
	for _, d := range s.state.Phones {
		list = append(list, d)
	}
	for _, d := range s.state.Retired {
		list = append(list, d)
	}
	return list
}
