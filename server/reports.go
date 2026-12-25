package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
)

const (
	maxConcurrentUploads = 2
	// A large report over a weak phone hotspot can take a while; nothing else needs this long.
	uploadDeadline = 2 * time.Hour
)

var (
	sha256Hex = regexp.MustCompile(`^[0-9a-f]{64}$`)
	zipMagic  = []byte("PK\x03\x04")
)

// reportStore keeps uploaded reports as opaque files named by their SHA-256. They are never unpacked or opened here.
type reportStore struct {
	cfg      config
	log      *slog.Logger
	dir      string
	incoming string
	slots    chan struct{}
	now      func() time.Time

	mu       sync.Mutex
	reserved int64 // bytes of uploads in progress, counted against the storage limit
	inFlight int   // uploads in progress, counted against the daily limit
}

func newReportStore(cfg config, log *slog.Logger) (*reportStore, error) {
	s := &reportStore{
		cfg:      cfg,
		log:      log,
		dir:      filepath.Join(cfg.dataDir, "reports"),
		incoming: filepath.Join(cfg.dataDir, "incoming"),
		slots:    make(chan struct{}, maxConcurrentUploads),
		now:      time.Now,
	}
	for _, dir := range []string{s.dir, s.incoming} {
		if err := os.MkdirAll(dir, 0o750); err != nil {
			return nil, fmt.Errorf("data folder: %w", err)
		}
	}
	// Nothing is uploading yet, so every partial file is left over from a restart.
	s.clean(0)
	return s, nil
}

func (s *server) handleUpload(w http.ResponseWriter, r *http.Request) {
	store := s.reports
	want := r.PathValue("sha256")
	if !sha256Hex.MatchString(want) {
		writeError(w, http.StatusBadRequest, "the path must end in the report's SHA-256 as 64 lowercase hex digits")
		return
	}
	switch {
	case r.ContentLength < 0:
		writeError(w, http.StatusLengthRequired, "send Content-Length")
		return
	case r.ContentLength < int64(len(zipMagic)):
		writeError(w, http.StatusBadRequest, "not a ZIP file")
		return
	case r.ContentLength > s.cfg.maxReport:
		writeError(w, http.StatusRequestEntityTooLarge, fmt.Sprintf("reports are limited to %d MB", s.cfg.maxReport>>20))
		return
	}

	select {
	case store.slots <- struct{}{}:
		defer func() { <-store.slots }()
	default:
		w.Header().Set("Retry-After", "60")
		writeError(w, http.StatusServiceUnavailable, "another upload is running")
		return
	}
	// The server's write timeout would otherwise end before a slow upload does, and the unit would get no receipt.
	conn := http.NewResponseController(w)
	deadline := store.now().Add(uploadDeadline)
	_ = conn.SetReadDeadline(deadline)
	_ = conn.SetWriteDeadline(deadline.Add(time.Minute))

	final := filepath.Join(store.dir, want+".zip")
	if _, err := os.Stat(final); err == nil {
		// The unit missed our earlier receipt. Read the body so the unit sees this answer rather than a broken pipe.
		_, _ = io.Copy(io.Discard, io.LimitReader(r.Body, r.ContentLength))
		writeJSON(w, http.StatusOK, map[string]any{"sha256": want, "duplicate": true})
		return
	}

	if status, message := store.reserve(r.ContentLength); status != 0 {
		if status == http.StatusTooManyRequests {
			w.Header().Set("Retry-After", "3600")
		}
		writeError(w, status, message)
		return
	}
	defer store.release(r.ContentLength)

	size, err := store.receive(r.Body, r.ContentLength, want, final)
	client := s.clientIP(r)
	var bad *badUpload
	switch {
	case errors.As(err, &bad):
		s.log.Warn("rejected report", "client", client, "reason", bad.reason)
		writeError(w, http.StatusBadRequest, bad.reason)
	case err != nil:
		s.log.Error("storing report", "client", client, "error", err)
		writeError(w, http.StatusInternalServerError, "could not store the report")
	default:
		s.log.Info("report received", "client", client, "sha256", want, "bytes", size)
		writeJSON(w, http.StatusCreated, map[string]any{"sha256": want, "bytes": size})
	}
}

type badUpload struct{ reason string }

func (b *badUpload) Error() string { return b.reason }

// receive streams the body to a partial file and renames it into place only when its length and SHA-256 match.
func (s *reportStore) receive(body io.Reader, length int64, want, final string) (int64, error) {
	part, err := os.CreateTemp(s.incoming, "*.part")
	if err != nil {
		return 0, err
	}
	keep := false
	defer func() {
		if !keep {
			_ = part.Close()
			_ = os.Remove(part.Name())
		}
	}()

	hash := sha256.New()
	head := make([]byte, len(zipMagic))
	limited := io.LimitReader(body, length)
	if _, err := io.ReadFull(limited, head); err != nil {
		return 0, &badUpload{"the upload ended early"}
	}
	if !bytes.Equal(head, zipMagic) {
		return 0, &badUpload{"not a ZIP file"}
	}
	hash.Write(head)
	if _, err := part.Write(head); err != nil {
		return 0, err
	}
	n, err := io.Copy(io.MultiWriter(part, hash), limited)
	n += int64(len(head))
	if err != nil {
		return n, &badUpload{"the upload ended early"}
	}
	if n != length {
		return n, &badUpload{fmt.Sprintf("received %d of %d bytes", n, length)}
	}
	if got := hex.EncodeToString(hash.Sum(nil)); got != want {
		return n, &badUpload{"checksum mismatch: the report changed or was cut short in transit"}
	}
	if err := part.Sync(); err != nil {
		return n, err
	}
	if err := part.Close(); err != nil {
		return n, err
	}
	if err := os.Chmod(part.Name(), 0o640); err != nil {
		return n, err
	}
	if err := os.Rename(part.Name(), final); err != nil {
		return n, err
	}
	keep = true
	return n, nil
}

// reserve applies the storage and daily limits, counting uploads that are still running.
func (s *reportStore) reserve(length int64) (int, string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	used, today, err := s.usage()
	if err != nil {
		s.log.Error("reading the report folder", "error", err)
		return http.StatusInternalServerError, "could not check the storage limit"
	}
	if today+s.inFlight >= s.cfg.maxUploadsDay {
		return http.StatusTooManyRequests, fmt.Sprintf("at most %d reports a day", s.cfg.maxUploadsDay)
	}
	if used+s.reserved+length > s.cfg.maxStorage {
		return http.StatusInsufficientStorage, "the report storage is full"
	}
	s.reserved += length
	s.inFlight++
	return 0, ""
}

func (s *reportStore) release(length int64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.reserved -= length
	s.inFlight--
}

func (s *reportStore) usage() (used int64, today int, err error) {
	entries, err := os.ReadDir(s.dir)
	if err != nil {
		return 0, 0, err
	}
	dayAgo := s.now().Add(-24 * time.Hour)
	for _, e := range entries {
		info, err := e.Info()
		if err != nil || !info.Mode().IsRegular() {
			continue
		}
		used += info.Size()
		if info.ModTime().After(dayAgo) {
			today++
		}
	}
	return used, today, nil
}

func (s *reportStore) cleanEvery(ctx context.Context, every time.Duration) {
	ticker := time.NewTicker(every)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			s.clean(uploadDeadline)
		}
	}
}

// clean deletes reports past the retention period and partial uploads older than partAge.
func (s *reportStore) clean(partAge time.Duration) {
	now := s.now()
	s.removeOlder(s.dir, ".zip", now.Add(-s.cfg.retention))
	s.removeOlder(s.incoming, ".part", now.Add(-partAge))
}

func (s *reportStore) removeOlder(dir, suffix string, before time.Time) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		s.log.Error("cleaning up", "folder", dir, "error", err)
		return
	}
	for _, e := range entries {
		info, err := e.Info()
		if err != nil || !info.Mode().IsRegular() || !strings.HasSuffix(e.Name(), suffix) || info.ModTime().After(before) {
			continue
		}
		if err := os.Remove(filepath.Join(dir, e.Name())); err != nil {
			s.log.Error("cleaning up", "file", e.Name(), "error", err)
			continue
		}
		s.log.Info("deleted", "file", e.Name(), "age", s.now().Sub(info.ModTime()).Round(time.Hour).String())
	}
}
