package main

import (
	"bytes"
	"encoding/base64"
	"image/png"
	"net/http"
	"os"
	"os/exec"
	"strings"
	"testing"
	"time"
)

// No listener is opened. An optional local ZXing jar allows decoding the QR with the Android reader.
func TestFamilyQRCode(t *testing.T) {
	local := ips()
	if len(local) == 0 {
		t.Skip("no private adapter")
	}
	r, e := newReceiver(t.TempDir(), "Example")
	must(t, e)
	r.server = &http.Server{}
	r.pin = digest([]byte("test certificate"))
	r.state.Phones["dummy"] = Device{ID: "demo", Name: "test"}
	a := App{r: r}
	if _, err := a.QR(local[0], "not-a-member"); err == nil {
		t.Fatal("unknown owner accepted")
	}
	url, e := a.QR(local[0], "demo")
	must(t, e)
	if r.pairOwner != "demo" || len(r.code) != 48 || time.Until(r.expires) > 5*time.Minute {
		t.Fatal("unbound pairing")
	}
	payload, e := base64.StdEncoding.DecodeString(strings.TrimPrefix(url, "data:image/png;base64,"))
	must(t, e)
	_, e = png.Decode(bytes.NewReader(payload))
	must(t, e)
	if jar := os.Getenv("GUIJIA_ZXING_TEST_JAR"); jar != "" {
		cmd := exec.Command("java", "-XX:ActiveProcessorCount=2", "-cp", jar, "../scripts/CheckQR.java")
		cmd.Stdin = bytes.NewReader(payload)
		if output, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("unable to decode QR: %v %s", err, output)
		}
		t.Log("ZXing decoded the desktop QR at display size")
	}
	first := r.code
	_, e = a.QR(local[0], "")
	must(t, e)
	if r.pairOwner != "" || r.code == first {
		t.Fatal("prior QR not invalidated")
	}
	a.CancelQR()
	if r.code != "" {
		t.Fatal("QR still active after cancel")
	}
}
