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
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	maxConcurrentUploads = 2
	// A large report over a weak phone hotspot can take a while; nothing else needs this long.
	uploadDeadline = 2 * time.Hour
	// A unit that lost its connection leaves the upload hanging. Giving up frees its slot; what arrived is kept.
	uploadIdle = 2 * time.Minute
	// How long an interrupted upload can be continued: the owner may not use the car every day.
	partRetention = 7 * 24 * time.Hour
)

var (
	sha256Hex = regexp.MustCompile(`^[0-9a-f]{64}$`)
	zipMagic  = []byte("PK\x03\x04")

	contentRange    = regexp.MustCompile(`^bytes (\d+)-(\d+)/(\d+)$`)
	errContentRange = errors.New("Content-Range must cover the rest of the report")
	errMissingPart  = errors.New("the server doesn't have the report up to there; ask again where to continue")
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
	active   map[string]*transfer // uploads in progress, by the report's SHA-256
	reserved int64                // bytes of uploads in progress, counted against the storage limit
	inFlight int                  // uploads in progress, counted against the daily limit
}

func newReportStore(cfg config, log *slog.Logger) (*reportStore, error) {
	s := &reportStore{
		cfg:      cfg,
		log:      log,
		dir:      filepath.Join(cfg.dataDir, "reports"),
		incoming: filepath.Join(cfg.dataDir, "incoming"),
		slots:    make(chan struct{}, maxConcurrentUploads),
		now:      time.Now,
		active:   map[string]*transfer{},
	}
	for _, dir := range []string{s.dir, s.incoming} {
		if err := os.MkdirAll(dir, 0o750); err != nil {
			return nil, fmt.Errorf("data folder: %w", err)
		}
	}
	s.clean()
	return s, nil
}

// handleReceived tells the unit how much of a report it already sent, so it can continue an interrupted upload. It
// needs the report's SHA-256, which only someone who has the report knows, and returns nothing from the report.
func (s *server) handleReceived(w http.ResponseWriter, r *http.Request) {
	store := s.reports
	sha := r.PathValue("sha256")
	if !sha256Hex.MatchString(sha) {
		writeError(w, http.StatusBadRequest, "the path must end in the report's SHA-256 as 64 lowercase hex digits")
		return
	}
	received, complete := int64(0), false
	if info, err := os.Stat(store.finalPath(sha)); err == nil {
		received, complete = info.Size(), true
	} else if info, err := os.Stat(store.partPath(sha)); err == nil {
		received = info.Size()
	}
	writeJSON(w, http.StatusOK, map[string]any{"sha256": sha, "received": received, "complete": complete})
}

// handleUpload stores a report. With "Content-Range: bytes <offset>-<last>/<total>" the body continues an interrupted
// upload at that offset; without it, the body is the whole report.
func (s *server) handleUpload(w http.ResponseWriter, r *http.Request) {
	store := s.reports
	want := r.PathValue("sha256")
	if !sha256Hex.MatchString(want) {
		writeError(w, http.StatusBadRequest, "the path must end in the report's SHA-256 as 64 lowercase hex digits")
		return
	}
	if r.ContentLength < 0 {
		writeError(w, http.StatusLengthRequired, "send Content-Length")
		return
	}
	offset, total, err := uploadRange(r.Header.Get("Content-Range"), r.ContentLength)
	switch {
	case err != nil:
		writeError(w, http.StatusBadRequest, err.Error())
		return
	case total < int64(len(zipMagic)):
		writeError(w, http.StatusBadRequest, "not a ZIP file")
		return
	case total > s.cfg.maxReport:
		writeError(w, http.StatusRequestEntityTooLarge, fmt.Sprintf("reports are limited to %d MB", s.cfg.maxReport>>20))
		return
	}

	// The server's write timeout would otherwise end before a slow upload does, and the unit would get no receipt.
	conn := http.NewResponseController(w)
	deadline := time.Now().Add(uploadDeadline)
	_ = conn.SetWriteDeadline(deadline.Add(time.Minute))
	upload := &transfer{body: r.Body, conn: conn, deadline: deadline, done: make(chan struct{})}
	store.begin(want, upload)
	defer store.end(want, upload)

	select {
	case store.slots <- struct{}{}:
		defer func() { <-store.slots }()
	default:
		w.Header().Set("Retry-After", "60")
		writeError(w, http.StatusServiceUnavailable, "another upload is running")
		return
	}

	if _, err := os.Stat(store.finalPath(want)); err == nil {
		// The unit missed our earlier receipt. Read the body so the unit sees this answer rather than a broken pipe.
		_, _ = io.Copy(io.Discard, io.LimitReader(upload, r.ContentLength))
		writeJSON(w, http.StatusOK, map[string]any{"sha256": want, "duplicate": true})
		return
	}

	if status, message := store.reserve(total); status != 0 {
		if status == http.StatusTooManyRequests {
			w.Header().Set("Retry-After", "3600")
		}
		writeError(w, status, message)
		return
	}
	defer store.release(total)

	err = store.receive(upload, offset, total, want)
	client := s.clientIP(r)
	var bad *badUpload
	switch {
	case errors.Is(err, errMissingPart):
		writeError(w, http.StatusConflict, err.Error())
	case errors.As(err, &bad):
		s.log.Warn("rejected report", "client", client, "reason", bad.reason)
		writeError(w, http.StatusBadRequest, bad.reason)
	case err != nil:
		s.log.Error("storing report", "client", client, "error", err)
		writeError(w, http.StatusInternalServerError, "could not store the report")
	default:
		s.log.Info("report received", "client", client, "sha256", want, "bytes", total, "continuedAt", offset)
		writeJSON(w, http.StatusCreated, map[string]any{"sha256": want, "bytes": total})
	}
}

// uploadRange returns where the body starts in the report, and the report's size.
func uploadRange(header string, length int64) (offset, total int64, err error) {
	if header == "" {
		return 0, length, nil
	}
	m := contentRange.FindStringSubmatch(header)
	if m == nil {
		return 0, 0, errContentRange
	}
	offset, err1 := strconv.ParseInt(m[1], 10, 64)
	last, err2 := strconv.ParseInt(m[2], 10, 64)
	total, err3 := strconv.ParseInt(m[3], 10, 64)
	if err1 != nil || err2 != nil || err3 != nil || offset > last || last != total-1 || length != total-offset {
		return 0, 0, errContentRange
	}
	return offset, total, nil
}

// transfer is the body of an upload in progress. It gives up when nothing arrives for a while, or when stopped.
type transfer struct {
	body     io.Reader
	conn     *http.ResponseController
	deadline time.Time
	done     chan struct{}

	mu      sync.Mutex
	stopped bool
}

func (t *transfer) Read(p []byte) (int, error) {
	t.mu.Lock()
	if t.stopped {
		t.mu.Unlock()
		return 0, errors.New("continued by another request")
	}
	next := time.Now().Add(uploadIdle)
	if next.After(t.deadline) {
		next = t.deadline
	}
	_ = t.conn.SetReadDeadline(next)
	t.mu.Unlock()
	return t.body.Read(p)
}

func (t *transfer) stop() {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.stopped = true
	_ = t.conn.SetReadDeadline(time.Now())
}

// begin makes t the only upload of this report. The unit sends a report once at a time, so an upload still open for it
// is on a connection the unit has lost: that one is stopped, and what it received stays.
func (s *reportStore) begin(sha string, t *transfer) {
	for {
		s.mu.Lock()
		old := s.active[sha]
		if old == nil {
			s.active[sha] = t
			s.mu.Unlock()
			return
		}
		s.mu.Unlock()
		old.stop()
		<-old.done
	}
}

func (s *reportStore) end(sha string, t *transfer) {
	s.mu.Lock()
	delete(s.active, sha)
	s.mu.Unlock()
	close(t.done)
}

func (s *reportStore) finalPath(sha string) string { return filepath.Join(s.dir, sha+".zip") }
func (s *reportStore) partPath(sha string) string  { return filepath.Join(s.incoming, sha+".part") }

type badUpload struct{ reason string }

func (b *badUpload) Error() string { return b.reason }

// receive writes the body to the report's partial file from offset on, and renames the file into place only when its
// length and SHA-256 match. A partial file whose upload was interrupted stays, so the unit can continue it.
func (s *reportStore) receive(body io.Reader, offset, total int64, want string) error {
	path := s.partPath(want)
	part, err := os.OpenFile(path, os.O_RDWR|os.O_CREATE, 0o600)
	if err != nil {
		return err
	}
	keep := false
	defer func() {
		_ = part.Close()
		if !keep {
			_ = os.Remove(path)
		}
	}()
	info, err := part.Stat()
	if err != nil {
		return err
	}
	if offset > info.Size() {
		keep = info.Size() > 0
		return errMissingPart
	}
	// The interrupted upload may have delivered more after the unit asked where to continue.
	if err := part.Truncate(offset); err != nil {
		return err
	}
	if _, err := part.Seek(offset, io.SeekStart); err != nil {
		return err
	}

	limited := io.LimitReader(body, total-offset)
	if offset == 0 {
		head := make([]byte, len(zipMagic))
		if _, err := io.ReadFull(limited, head); err != nil {
			return &badUpload{"the upload ended early"}
		}
		if !bytes.Equal(head, zipMagic) {
			return &badUpload{"not a ZIP file"}
		}
		if _, err := part.Write(head); err != nil {
			return err
		}
	}
	_, copyErr := io.Copy(part, limited)
	if info, err = part.Stat(); err != nil {
		return err
	}
	if size := info.Size(); size != total {
		var write *os.PathError
		if errors.As(copyErr, &write) {
			return copyErr
		}
		keep = true
		return &badUpload{fmt.Sprintf("the upload ended early: received %d of %d bytes", size, total)}
	}

	if _, err := part.Seek(0, io.SeekStart); err != nil {
		return err
	}
	hash := sha256.New()
	if _, err := io.Copy(hash, part); err != nil {
		return err
	}
	if got := hex.EncodeToString(hash.Sum(nil)); got != want {
		return &badUpload{"checksum mismatch: the report changed or was cut short in transit"}
	}
	if err := part.Sync(); err != nil {
		return err
	}
	if err := part.Chmod(0o640); err != nil {
		return err
	}
	if err := os.Rename(path, s.finalPath(want)); err != nil {
		return err
	}
	keep = true
	return nil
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

// usage adds up the stored reports and the interrupted uploads. Uploads in progress are in reserved instead.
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
	parts, err := os.ReadDir(s.incoming)
	if err != nil {
		return 0, 0, err
	}
	for _, e := range parts {
		if s.active[strings.TrimSuffix(e.Name(), ".part")] != nil {
			continue
		}
		if info, err := e.Info(); err == nil && info.Mode().IsRegular() {
			used += info.Size()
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
			s.clean()
		}
	}
}

// clean deletes reports past the retention period and interrupted uploads that nobody continued.
func (s *reportStore) clean() {
	now := s.now()
	s.removeOlder(s.dir, ".zip", now.Add(-s.cfg.retention))
	s.removeOlder(s.incoming, ".part", now.Add(-partRetention))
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
