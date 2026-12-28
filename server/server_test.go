package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

const testKey = "test-device-key"

func testConfig(t *testing.T) config {
	t.Helper()
	sum := sha256.Sum256([]byte(testKey))
	return config{
		dataDir:       t.TempDir(),
		releasesDir:   t.TempDir(),
		keyHashes:     [][]byte{sum[:]},
		maxReport:     1 << 20,
		maxStorage:    4 << 20,
		maxUploadsDay: 3,
		retention:     90 * 24 * time.Hour,
	}
}

func newTestServer(t *testing.T, cfg config) *server {
	t.Helper()
	s, err := newServer(cfg, slog.New(slog.NewTextHandler(io.Discard, nil)))
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func do(s *server, method, path, key string, body []byte) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, bytes.NewReader(body))
	if key != "" {
		r.Header.Set("Authorization", "Bearer "+key)
	}
	w := httptest.NewRecorder()
	s.routes().ServeHTTP(w, r)
	return w
}

func zipReport(content string) ([]byte, string) {
	b := append([]byte("PK\x03\x04"), content...)
	sum := sha256.Sum256(b)
	return b, hex.EncodeToString(sum[:])
}

func upload(s *server, body []byte, sha string) *httptest.ResponseRecorder {
	return do(s, http.MethodPut, "/v1/reports/"+sha, testKey, body)
}

func TestHealthNeedsNoKey(t *testing.T) {
	s := newTestServer(t, testConfig(t))
	if w := do(s, http.MethodGet, "/healthz", "", nil); w.Code != http.StatusOK {
		t.Fatalf("got %d", w.Code)
	}
}

func TestEveryDeviceEndpointNeedsTheKey(t *testing.T) {
	s := newTestServer(t, testConfig(t))
	body, sha := zipReport("x")
	for _, c := range []struct{ method, path string }{
		{http.MethodGet, "/v1/update"},
		{http.MethodGet, "/v1/apk/1"},
		{http.MethodGet, "/v1/launcher/update"},
		{http.MethodGet, "/v1/launcher/apk/1"},
		{http.MethodPut, "/v1/reports/" + sha},
	} {
		for _, key := range []string{"", "wrong"} {
			if w := do(s, c.method, c.path, key, body); w.Code != http.StatusUnauthorized {
				t.Errorf("%s %s with key %q: got %d", c.method, c.path, key, w.Code)
			}
		}
	}
}

func TestNoWayToListOrReadReports(t *testing.T) {
	s := newTestServer(t, testConfig(t))
	body, sha := zipReport("private")
	if w := upload(s, body, sha); w.Code != http.StatusCreated {
		t.Fatalf("upload: %d", w.Code)
	}
	for _, path := range []string{"/v1/reports", "/v1/reports/", "/v1/reports/" + sha, "/reports/" + sha + ".zip"} {
		if w := do(s, http.MethodGet, path, testKey, nil); w.Code != http.StatusNotFound && w.Code != http.StatusMethodNotAllowed {
			t.Errorf("GET %s: got %d", path, w.Code)
		}
	}
}

func TestRepeatedKeyFailuresAreBlocked(t *testing.T) {
	s := newTestServer(t, testConfig(t))
	for i := 0; i < maxAuthFailures; i++ {
		do(s, http.MethodGet, "/v1/update", "wrong", nil)
	}
	if w := do(s, http.MethodGet, "/v1/update", testKey, nil); w.Code != http.StatusTooManyRequests {
		t.Fatalf("even the right key should wait after %d failures, got %d", maxAuthFailures, w.Code)
	}
	s.failures.now = func() time.Time { return time.Now().Add(authFailureWindow) }
	if w := do(s, http.MethodGet, "/v1/update", testKey, nil); w.Code != http.StatusNotFound {
		t.Fatalf("after the window: got %d", w.Code)
	}
}

func TestUploadStoresByChecksumOnce(t *testing.T) {
	cfg := testConfig(t)
	s := newTestServer(t, cfg)
	body, sha := zipReport("report")
	if w := upload(s, body, sha); w.Code != http.StatusCreated {
		t.Fatalf("first upload: %d %s", w.Code, w.Body)
	}
	stored, err := os.ReadFile(filepath.Join(cfg.dataDir, "reports", sha+".zip"))
	if err != nil || !bytes.Equal(stored, body) {
		t.Fatalf("stored file: %v", err)
	}
	w := upload(s, body, sha)
	var answer map[string]any
	_ = json.Unmarshal(w.Body.Bytes(), &answer)
	if w.Code != http.StatusOK || answer["duplicate"] != true {
		t.Fatalf("second upload: %d %s", w.Code, w.Body)
	}
	assertFiles(t, filepath.Join(cfg.dataDir, "reports"), 1)
}

// slowBody delivers nothing for a while, like a large report over a weak hotspot.
type slowBody struct {
	io.Reader
	delay time.Duration
}

func (b *slowBody) Read(p []byte) (int, error) {
	time.Sleep(b.delay)
	b.delay = 0
	return b.Reader.Read(p)
}

// The write timeout runs from the start of a request, so an upload that outlasts it must still get its answer:
// without one, the unit sends the whole report again.
func TestUploadSlowerThanTheWriteTimeoutIsConfirmed(t *testing.T) {
	ts := httptest.NewUnstartedServer(newTestServer(t, testConfig(t)).routes())
	ts.Config.WriteTimeout = 50 * time.Millisecond
	ts.Start()
	defer ts.Close()

	body, sha := zipReport("a large report")
	for _, c := range []struct {
		name string
		want int
	}{
		{"new report", http.StatusCreated},
		{"duplicate", http.StatusOK},
	} {
		r, err := http.NewRequest(http.MethodPut, ts.URL+"/v1/reports/"+sha, &slowBody{bytes.NewReader(body), 200 * time.Millisecond})
		if err != nil {
			t.Fatal(err)
		}
		r.ContentLength = int64(len(body))
		r.Header.Set("Authorization", "Bearer "+testKey)
		resp, err := ts.Client().Do(r)
		if err != nil {
			t.Errorf("%s: no answer: %v", c.name, err)
			continue
		}
		_ = resp.Body.Close()
		if resp.StatusCode != c.want {
			t.Errorf("%s: got %d, want %d", c.name, resp.StatusCode, c.want)
		}
	}
}

func TestBadUploadsLeaveNothing(t *testing.T) {
	cfg := testConfig(t)
	s := newTestServer(t, cfg)
	body, sha := zipReport("report")
	other, _ := zipReport("other")
	notZip := []byte("plain text, not a zip")
	notZipSum := sha256.Sum256(notZip)
	for name, c := range map[string]struct {
		body []byte
		path string
		want int
	}{
		"wrong checksum": {other, sha, http.StatusBadRequest},
		"not a ZIP":      {notZip, hex.EncodeToString(notZipSum[:]), http.StatusBadRequest},
		"not a hash":     {body, "report.zip", http.StatusBadRequest},
		"uppercase hex":  {body, "A" + sha[1:], http.StatusBadRequest},
		"too large":      {make([]byte, cfg.maxReport+1), sha, http.StatusRequestEntityTooLarge},
	} {
		if w := upload(s, c.body, c.path); w.Code != c.want {
			t.Errorf("%s: got %d, want %d", name, w.Code, c.want)
		}
	}
	// The router cleans the path and redirects before any handler sees it.
	if w := upload(s, body, "../../etc/passwd"); w.Code < 300 {
		t.Errorf("path traversal: got %d", w.Code)
	}
	assertFiles(t, filepath.Join(cfg.dataDir, "reports"), 0)
	assertFiles(t, filepath.Join(cfg.dataDir, "incoming"), 0)
}

func TestShortBodyIsRejected(t *testing.T) {
	cfg := testConfig(t)
	s := newTestServer(t, cfg)
	body, sha := zipReport("report")
	r := httptest.NewRequest(http.MethodPut, "/v1/reports/"+sha, bytes.NewReader(body[:len(body)-2]))
	r.ContentLength = int64(len(body))
	r.Header.Set("Authorization", "Bearer "+testKey)
	w := httptest.NewRecorder()
	s.routes().ServeHTTP(w, r)
	if w.Code != http.StatusBadRequest {
		t.Fatalf("got %d", w.Code)
	}
	assertFiles(t, filepath.Join(cfg.dataDir, "incoming"), 0)
}

func TestDailyLimit(t *testing.T) {
	cfg := testConfig(t)
	s := newTestServer(t, cfg)
	for i := 0; i < cfg.maxUploadsDay; i++ {
		body, sha := zipReport(fmt.Sprint(i))
		if w := upload(s, body, sha); w.Code != http.StatusCreated {
			t.Fatalf("upload %d: %d", i, w.Code)
		}
	}
	body, sha := zipReport("one more")
	if w := upload(s, body, sha); w.Code != http.StatusTooManyRequests {
		t.Fatalf("got %d", w.Code)
	}
	s.reports.now = func() time.Time { return time.Now().Add(25 * time.Hour) }
	if w := upload(s, body, sha); w.Code != http.StatusCreated {
		t.Fatalf("next day: %d", w.Code)
	}
}

func TestStorageLimit(t *testing.T) {
	cfg := testConfig(t)
	cfg.maxStorage = 30
	s := newTestServer(t, cfg)
	body, sha := zipReport("twenty bytes long..")
	if w := upload(s, body, sha); w.Code != http.StatusCreated {
		t.Fatalf("first: %d", w.Code)
	}
	body, sha = zipReport("another twenty bytes")
	if w := upload(s, body, sha); w.Code != http.StatusInsufficientStorage {
		t.Fatalf("got %d", w.Code)
	}
}

func TestOnlyTheProxyMayConnect(t *testing.T) {
	cfg := testConfig(t)
	cfg.allowedPeers = mustIPs("192.168.111.65")
	s := newTestServer(t, cfg)
	for addr, want := range map[string]int{
		"192.168.111.65:5000":  http.StatusOK,
		"127.0.0.1:5000":       http.StatusOK,
		"192.168.111.20:5000":  http.StatusForbidden,
		"[2001:db8::1]:5000":   http.StatusForbidden,
		"203.0.113.9:5000":     http.StatusForbidden,
		"192.168.111.650:5000": http.StatusForbidden,
	} {
		r := httptest.NewRequest(http.MethodGet, "/healthz", nil)
		r.RemoteAddr = addr
		w := httptest.NewRecorder()
		s.routes().ServeHTTP(w, r)
		if w.Code != want {
			t.Errorf("%s: got %d, want %d", addr, w.Code, want)
		}
	}
}

func TestFailuresCountPerForwardedClient(t *testing.T) {
	cfg := testConfig(t)
	cfg.allowedPeers = mustIPs("192.168.111.65")
	s := newTestServer(t, cfg)
	request := func(client, key string) int {
		r := httptest.NewRequest(http.MethodGet, "/v1/update", nil)
		r.RemoteAddr = "192.168.111.65:443"
		r.Header.Set("X-Real-IP", client)
		r.Header.Set("Authorization", "Bearer "+key)
		w := httptest.NewRecorder()
		s.routes().ServeHTTP(w, r)
		return w.Code
	}
	for i := 0; i < maxAuthFailures; i++ {
		request("203.0.113.9", "wrong")
	}
	if code := request("203.0.113.9", testKey); code != http.StatusTooManyRequests {
		t.Errorf("attacker: got %d", code)
	}
	if code := request("198.51.100.7", testKey); code != http.StatusNotFound {
		t.Errorf("the unit behind another address: got %d", code)
	}
}

func TestRetention(t *testing.T) {
	cfg := testConfig(t)
	s := newTestServer(t, cfg)
	body, sha := zipReport("old")
	upload(s, body, sha)
	part := filepath.Join(cfg.dataDir, "incoming", "x.part")
	if err := os.WriteFile(part, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	s.reports.clean(uploadDeadline)
	assertFiles(t, filepath.Join(cfg.dataDir, "reports"), 1)
	assertFiles(t, filepath.Join(cfg.dataDir, "incoming"), 1)

	s.reports.now = func() time.Time { return time.Now().Add(cfg.retention + time.Hour) }
	s.reports.clean(uploadDeadline)
	assertFiles(t, filepath.Join(cfg.dataDir, "reports"), 0)
	assertFiles(t, filepath.Join(cfg.dataDir, "incoming"), 0)
}

func TestNoReleaseMeansNoUpdate(t *testing.T) {
	s := newTestServer(t, testConfig(t))
	if w := do(s, http.MethodGet, "/v1/update", testKey, nil); w.Code != http.StatusNotFound {
		t.Fatalf("got %d", w.Code)
	}
}

func TestServesAValidRelease(t *testing.T) {
	cfg := testConfig(t)
	apk := fakeAPK(t, []byte("certificate"))
	writeRelease(t, cfg.releasesDir, probeApp, apk, 4)
	s := newTestServer(t, cfg)

	w := do(s, http.MethodGet, "/v1/update", testKey, nil)
	var u update
	if err := json.Unmarshal(w.Body.Bytes(), &u); err != nil || u.VersionCode != 4 {
		t.Fatalf("update: %d %s", w.Code, w.Body)
	}
	w = do(s, http.MethodGet, "/v1/apk/4", testKey, nil)
	if w.Code != http.StatusOK || !bytes.Equal(w.Body.Bytes(), apk) {
		t.Fatalf("apk: %d", w.Code)
	}
	if w := do(s, http.MethodGet, "/v1/apk/3", testKey, nil); w.Code != http.StatusNotFound {
		t.Fatalf("old version: %d", w.Code)
	}
}

// Each app gets its own builds: Car Probe must never be offered the launcher, nor the other way round.
func TestServesEachAppItsOwnRelease(t *testing.T) {
	cfg := testConfig(t)
	probe := fakeAPK(t, []byte("certificate"))
	launcher := append([]byte("PK\x03\x04 launcher"), probe...)
	// The appended bytes move the central directory, which the end record points at.
	binary.LittleEndian.PutUint32(launcher[len(launcher)-6:], uint32(len(launcher)-22-4))
	writeRelease(t, cfg.releasesDir, launcherApp, launcher, 7)
	s := newTestServer(t, cfg)
	if w := do(s, http.MethodGet, "/v1/update", testKey, nil); w.Code != http.StatusNotFound {
		t.Fatalf("Car Probe without a release: %d %s", w.Code, w.Body)
	}

	writeRelease(t, cfg.releasesDir, probeApp, probe, 4)
	s = newTestServer(t, cfg)
	for _, c := range []struct {
		base, pkg string
		version   int
		apk       []byte
	}{
		{"/v1", "net.lipkau.binnacle.probe", 4, probe},
		{"/v1/launcher", "net.lipkau.binnacle.launcher", 7, launcher},
	} {
		var u update
		w := do(s, http.MethodGet, c.base+"/update", testKey, nil)
		if err := json.Unmarshal(w.Body.Bytes(), &u); err != nil || u.Package != c.pkg || u.VersionCode != c.version {
			t.Errorf("%s/update: %d %s", c.base, w.Code, w.Body)
		}
		w = do(s, http.MethodGet, fmt.Sprintf("%s/apk/%d", c.base, c.version), testKey, nil)
		if w.Code != http.StatusOK || !bytes.Equal(w.Body.Bytes(), c.apk) {
			t.Errorf("%s/apk/%d: %d", c.base, c.version, w.Code)
		}
	}

	// A Car Probe build in the launcher's folder.
	writeRelease(t, cfg.releasesDir, app{pkg: probeApp.pkg, folder: launcherApp.folder, apk: launcherApp.apk}, probe, 8)
	if _, err := loadRelease(cfg.releasesDir, launcherApp); err == nil {
		t.Error("offers the launcher another app")
	}
}

func TestRefusesAReleaseThatCannotInstall(t *testing.T) {
	cfg := testConfig(t)
	apk := fakeAPK(t, []byte("certificate"))
	writeRelease(t, cfg.releasesDir, probeApp, apk, 4)
	if err := os.WriteFile(filepath.Join(cfg.releasesDir, probeApp.apkName(4)), append(apk, 0), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := loadRelease(cfg.releasesDir, probeApp); err == nil {
		t.Error("accepted an APK that doesn't match its checksum")
	}

	probeCert = "0000000000000000000000000000000000000000000000000000000000000000"
	defer resetProbeCert()
	writeRelease(t, cfg.releasesDir, probeApp, apk, 4)
	if _, err := loadRelease(cfg.releasesDir, probeApp); err == nil {
		t.Error("accepted an APK signed with another key")
	}
}

// A release written before Car Probe moved to net.lipkau.binnacle.probe stays in the folder until the next release.sh.
func TestOffersNothingForTheOldPackage(t *testing.T) {
	cfg := testConfig(t)
	writeRelease(t, cfg.releasesDir, probeApp, fakeAPK(t, []byte("certificate")), 4)
	defer resetProbeCert()
	path := filepath.Join(cfg.releasesDir, "update.json")
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var u update
	if err := json.Unmarshal(raw, &u); err != nil {
		t.Fatal(err)
	}
	u.Package = "app.carprobe.dynavin"
	raw, _ = json.Marshal(u)
	if err := os.WriteFile(path, raw, 0o600); err != nil {
		t.Fatal(err)
	}

	s := newTestServer(t, cfg)
	if w := do(s, http.MethodGet, "/v1/update", testKey, nil); w.Code != http.StatusNotFound {
		t.Errorf("update: got %d", w.Code)
	}
	if w := do(s, http.MethodGet, "/v1/apk/4", testKey, nil); w.Code != http.StatusNotFound {
		t.Errorf("apk: got %d", w.Code)
	}
}

func TestNewBuildsAreOfferedWithoutARestart(t *testing.T) {
	cfg := testConfig(t)
	s := newTestServer(t, cfg)
	if w := do(s, http.MethodGet, "/v1/update", testKey, nil); w.Code != http.StatusNotFound {
		t.Fatalf("empty folder: %d", w.Code)
	}
	apk := fakeAPK(t, []byte("certificate"))
	for _, version := range []int{4, 5} {
		writeRelease(t, cfg.releasesDir, probeApp, apk, version)
		// A new file in the same nanosecond would look unchanged; real publishes are seconds apart.
		later := time.Now().Add(time.Duration(version) * time.Second)
		_ = os.Chtimes(filepath.Join(cfg.releasesDir, "update.json"), later, later)
		var u update
		w := do(s, http.MethodGet, "/v1/update", testKey, nil)
		if err := json.Unmarshal(w.Body.Bytes(), &u); err != nil || u.VersionCode != version {
			t.Fatalf("version %d: %d %s", version, w.Code, w.Body)
		}
		if w := do(s, http.MethodGet, fmt.Sprintf("/v1/apk/%d", version), testKey, nil); w.Code != http.StatusOK {
			t.Fatalf("apk %d: %d", version, w.Code)
		}
	}

	// A broken publish is withheld, not served and not fatal.
	if err := os.WriteFile(filepath.Join(cfg.releasesDir, probeApp.apkName(5)), []byte("truncated"), 0o600); err != nil {
		t.Fatal(err)
	}
	later := time.Now().Add(time.Minute)
	_ = os.Chtimes(filepath.Join(cfg.releasesDir, "update.json"), later, later)
	if w := do(s, http.MethodGet, "/v1/update", testKey, nil); w.Code != http.StatusNotFound {
		t.Fatalf("broken release: %d", w.Code)
	}
}

func TestCertificateOfTheRealAPK(t *testing.T) {
	path := os.Getenv("CAR_PROBE_APK")
	if path == "" {
		t.Skip("set CAR_PROBE_APK to a signed Car Probe APK")
	}
	apk, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	cert, err := apkCertSHA256(apk)
	if err != nil || cert != probeCertSHA256 {
		t.Fatalf("got %s, %v", cert, err)
	}
}

func assertFiles(t *testing.T, dir string, want int) {
	t.Helper()
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != want {
		t.Errorf("%s holds %d files, want %d", dir, len(entries), want)
	}
}

func mustIPs(list ...string) (out []net.IP) {
	for _, s := range list {
		out = append(out, net.ParseIP(s))
	}
	return out
}

func resetProbeCert() { probeCert = probeCertSHA256 }

func writeRelease(t *testing.T, releasesDir string, a app, apk []byte, versionCode int) {
	t.Helper()
	dir := filepath.Join(releasesDir, a.folder)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256(apk)
	cert, err := apkCertSHA256(apk)
	if err != nil {
		t.Fatal(err)
	}
	u := update{Package: a.pkg, VersionCode: versionCode, VersionName: "1.3", SHA256: hex.EncodeToString(sum[:]),
		Size: int64(len(apk)), CertSHA256: cert, Notes: "test"}
	raw, _ := json.Marshal(u)
	if err := os.WriteFile(filepath.Join(dir, "update.json"), raw, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, a.apkName(versionCode)), apk, 0o600); err != nil {
		t.Fatal(err)
	}
}

// fakeAPK builds the smallest file the parser accepts: a v2 signing block holding one certificate, followed by a
// central directory and its end record. Tests set probeCert to this certificate's hash.
func fakeAPK(t *testing.T, cert []byte) []byte {
	t.Helper()
	prefixed := func(parts ...[]byte) []byte {
		body := bytes.Join(parts, nil)
		return append(binary.LittleEndian.AppendUint32(nil, uint32(len(body))), body...)
	}

	signedData := append(prefixed(), prefixed(prefixed(cert))...) // no digests, one certificate
	value := prefixed(prefixed(prefixed(signedData)))             // signers > signer > signed data
	pair := binary.LittleEndian.AppendUint64(nil, uint64(4+len(value)))
	pair = binary.LittleEndian.AppendUint32(pair, 0x7109871a)
	pair = append(pair, value...)
	size := uint64(len(pair) + 8 + 16)
	block := binary.LittleEndian.AppendUint64(nil, size)
	block = append(block, pair...)
	block = binary.LittleEndian.AppendUint64(block, size)
	block = append(block, "APK Sig Block 42"...)

	apk := append([]byte("PK\x03\x04 entries "), block...)
	cd := len(apk)
	apk = append(apk, "PK\x01\x02"...)
	eocd := make([]byte, 22)
	binary.LittleEndian.PutUint32(eocd, 0x06054b50)
	binary.LittleEndian.PutUint32(eocd[16:], uint32(cd))
	apk = append(apk, eocd...)

	sum := sha256.Sum256(cert)
	probeCert = hex.EncodeToString(sum[:])
	t.Cleanup(resetProbeCert)
	return apk
}
