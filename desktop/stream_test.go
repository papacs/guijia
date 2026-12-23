package main

import (
	"bytes"
	"testing"
)

// Measure a multi-block transfer without keeping the whole file in the receiver.
// The target is an isolated temporary directory. One iteration is enough for a local smoke run.
func BenchmarkLocalArchive(b *testing.B) {
	data := bytes.Repeat([]byte("0123456789abcdef"), 1024*1024)
	m := demo("sample")
	m.Name = "video.mp4"
	m.Size = int64(len(data))
	m.Hash = digest(data)
	dir := b.TempDir()
	b.SetBytes(m.Size)
	b.ReportAllocs()
	b.ResetTimer()
	for n := 0; n < b.N; n++ {
		v, e := openVault(dir)
		if e != nil {
			b.Fatal(e)
		}
		if _, e = v.start(m); e != nil {
			b.Fatal(e)
		}
		for pos := 0; pos < len(data); pos += chunkSize {
			if pos == 2*chunkSize {
				v.close()
				v, e = openVault(dir)
				if e != nil {
					b.Fatal(e)
				}
				resumed, err := v.start(m)
				if err != nil || resumed.Offset != int64(pos) {
					b.Fatalf("resume %v, %v", resumed, err)
				}
			}
			_, e = v.append(m, int64(pos), bytes.NewReader(data[pos:pos+chunkSize]), chunkSize)
			if e != nil {
				b.Fatal(e)
			}
		}
		r, e := v.commit(m)
		if e != nil || !r.Verified || !v.proof(m) {
			b.Fatalf("verify %v, %v", r, e)
		}
		b.StopTimer()
		if e = v.root.Remove(m.destination()); e != nil {
			b.Fatal(e)
		}
		if e = v.root.Remove(receipt(m.Hash)); e != nil {
			b.Fatal(e)
		}
		v.close()
		b.StartTimer()
	}
}
