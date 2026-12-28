package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"time"
)

// app is an app whose builds the unit can fetch.
type app struct {
	pkg string
	// folder holds its release, relative to the releases folder. Car Probe's is the releases folder itself: servers
	// that knew only Car Probe read it there.
	folder string
	// apk is what its APK files are named before the version code.
	apk string
}

var (
	probeApp    = app{pkg: "net.lipkau.binnacle.probe", folder: ".", apk: "car-probe"}
	launcherApp = app{pkg: "net.lipkau.binnacle.launcher", folder: "launcher", apk: "binnacle"}
)

// probeCert is the certificate Car Probe and the launcher are signed with (see probe/build.sh). Android refuses an
// update signed with anything else, so the server refuses to offer one. A variable only so tests can sign with another.
var probeCert = probeCertSHA256

const probeCertSHA256 = "7fbcacec103e84ed495a321ae4b6d3e8d1547c6ef4455894bb1b5a406d650481"

// update is update.json in the releases folder, written by release.sh and served to the unit as it is.
type update struct {
	Package     string `json:"package"`
	VersionCode int    `json:"versionCode"`
	VersionName string `json:"versionName"`
	SHA256      string `json:"sha256"`
	Size        int64  `json:"size"`
	CertSHA256  string `json:"certSha256"`
	Notes       string `json:"notes"`
}

type release struct {
	info    update
	apk     []byte
	modTime time.Time
}

func (a app) apkName(versionCode int) string {
	return fmt.Sprintf("%s-%d.apk", a.apk, versionCode)
}

// loadRelease reads and checks the app's release in the releases folder. No update.json means there is nothing to offer.
func loadRelease(releasesDir string, a app) (*release, error) {
	dir := filepath.Join(releasesDir, a.folder)
	raw, err := os.ReadFile(filepath.Join(dir, "update.json"))
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var u update
	if err := json.Unmarshal(raw, &u); err != nil {
		return nil, fmt.Errorf("update.json: %w", err)
	}
	if u.Package != a.pkg || u.VersionCode <= 0 || u.VersionName == "" {
		return nil, errors.New("update.json: package, versionCode or versionName is wrong")
	}
	path := filepath.Join(dir, a.apkName(u.VersionCode))
	apk, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	sum := sha256.Sum256(apk)
	if hex.EncodeToString(sum[:]) != u.SHA256 || int64(len(apk)) != u.Size {
		return nil, fmt.Errorf("%s doesn't match the checksum or size in update.json", filepath.Base(path))
	}
	cert, err := apkCertSHA256(apk)
	if err != nil {
		return nil, fmt.Errorf("%s: %w", filepath.Base(path), err)
	}
	if cert != probeCert || u.CertSHA256 != probeCert {
		return nil, fmt.Errorf("%s is signed with certificate %s, not the apps' own", filepath.Base(path), cert)
	}
	info, err := os.Stat(path)
	if err != nil {
		return nil, err
	}
	return &release{info: u, apk: apk, modTime: info.ModTime()}, nil
}

// releases watches the release of one app in the releases folder, which probe/release.sh and launcher/release.sh write
// on the coding host and the server mounts read-only. A new build is offered on the next request; one that fails a check is never offered.
type releases struct {
	dir string
	app app
	log *slog.Logger

	mu      sync.Mutex
	stamp   string
	current *release
}

// get returns the release to offer, re-reading the folder when update.json has changed since the last request.
func (r *releases) get() *release {
	r.mu.Lock()
	defer r.mu.Unlock()
	stamp := ""
	if info, err := os.Stat(filepath.Join(r.dir, r.app.folder, "update.json")); err == nil {
		stamp = fmt.Sprintf("%d %d", info.ModTime().UnixNano(), info.Size())
	}
	if stamp == r.stamp {
		return r.current
	}
	r.stamp = stamp
	rel, err := loadRelease(r.dir, r.app)
	if err != nil {
		r.log.Error("release refused; offering none", "package", r.app.pkg, "error", err)
		rel = nil
	} else {
		r.log.Info("release", "package", r.app.pkg, "version", rel.describe())
	}
	r.current = rel
	return rel
}

func (r *release) describe() string {
	if r == nil {
		return "none"
	}
	return fmt.Sprintf("%s (%d)", r.info.VersionName, r.info.VersionCode)
}

func (r *releases) handleUpdate(w http.ResponseWriter, _ *http.Request) {
	rel := r.get()
	if rel == nil {
		writeError(w, http.StatusNotFound, "no release")
		return
	}
	writeJSON(w, http.StatusOK, rel.info)
}

func (r *releases) handleAPK(w http.ResponseWriter, req *http.Request) {
	rel := r.get()
	code, err := strconv.Atoi(req.PathValue("versionCode"))
	if rel == nil || err != nil || code != rel.info.VersionCode {
		writeError(w, http.StatusNotFound, "no such version")
		return
	}
	w.Header().Set("Content-Type", "application/vnd.android.package-archive")
	w.Header().Set("Content-Disposition", `attachment; filename="`+r.app.apkName(code)+`"`)
	http.ServeContent(w, req, "", rel.modTime, bytes.NewReader(rel.apk))
}

// apkCertSHA256 returns the SHA-256 of the first signer's certificate from the APK Signature Scheme v2 or v3 block.
// The unit verifies the signature itself; this only makes sure the server never offers an APK from another key.
func apkCertSHA256(apk []byte) (string, error) {
	block, err := signingBlock(apk)
	if err != nil {
		return "", err
	}
	pairs := map[uint32][]byte{}
	for len(block) > 0 {
		if len(block) < 12 {
			return "", errors.New("malformed signing block")
		}
		n := binary.LittleEndian.Uint64(block)
		if n < 4 || n > uint64(len(block)-8) {
			return "", errors.New("malformed signing block")
		}
		pairs[binary.LittleEndian.Uint32(block[8:])] = block[12 : 8+n]
		block = block[8+n:]
	}
	for _, id := range []uint32{0x7109871a, 0xf05368c0} { // v2, then v3
		value, ok := pairs[id]
		if !ok {
			continue
		}
		// signers > first signer > signed data > (digests, certificates) > first certificate
		signers, _, err := lengthPrefixed(value)
		if err != nil {
			return "", err
		}
		signer, _, err := lengthPrefixed(signers)
		if err != nil {
			return "", err
		}
		signed, _, err := lengthPrefixed(signer)
		if err != nil {
			return "", err
		}
		_, rest, err := lengthPrefixed(signed)
		if err != nil {
			return "", err
		}
		certs, _, err := lengthPrefixed(rest)
		if err != nil {
			return "", err
		}
		cert, _, err := lengthPrefixed(certs)
		if err != nil {
			return "", err
		}
		sum := sha256.Sum256(cert)
		return hex.EncodeToString(sum[:]), nil
	}
	return "", errors.New("no v2 or v3 signature")
}

// signingBlock returns the ID-value pairs of the APK Signing Block, which sits right before the central directory.
func signingBlock(apk []byte) ([]byte, error) {
	const eocdSize = 22
	if len(apk) < eocdSize {
		return nil, errors.New("not an APK")
	}
	eocd := -1
	for i := len(apk) - eocdSize; i >= 0 && i >= len(apk)-eocdSize-0xffff; i-- {
		if binary.LittleEndian.Uint32(apk[i:]) == 0x06054b50 {
			eocd = i
			break
		}
	}
	if eocd < 0 {
		return nil, errors.New("not an APK")
	}
	cd := int(binary.LittleEndian.Uint32(apk[eocd+16:]))
	if cd < 32 || cd > eocd || string(apk[cd-16:cd]) != "APK Sig Block 42" {
		return nil, errors.New("unsigned APK")
	}
	size := binary.LittleEndian.Uint64(apk[cd-24:])
	start := int64(cd) - int64(size) - 8
	if size < 24 || start < 0 {
		return nil, errors.New("malformed signing block")
	}
	return apk[start+8 : cd-24], nil
}

func lengthPrefixed(b []byte) (value, rest []byte, err error) {
	if len(b) < 4 {
		return nil, nil, errors.New("malformed signature")
	}
	n := binary.LittleEndian.Uint32(b)
	if uint64(n) > uint64(len(b)-4) {
		return nil, nil, errors.New("malformed signature")
	}
	return b[4 : 4+n], b[4+n:], nil
}
