package main

import (
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log/slog"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

const (
	maxAuthFailures   = 10
	authFailureWindow = time.Hour
	maxTrackedClients = 10000
)

type server struct {
	cfg      config
	log      *slog.Logger
	probe    *releases
	launcher *releases
	reports  *reportStore
	failures *failureLimiter
}

func newServer(cfg config, log *slog.Logger) (*server, error) {
	reports, err := newReportStore(cfg, log)
	if err != nil {
		return nil, err
	}
	watch := func(a app) *releases {
		return &releases{dir: cfg.releasesDir, app: a, log: log, stamp: "unread"}
	}
	return &server{cfg: cfg, log: log, probe: watch(probeApp), launcher: watch(launcherApp), reports: reports, failures: newFailureLimiter()}, nil
}

func (s *server) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		_, _ = w.Write([]byte("ok\n"))
	})
	mux.Handle("GET /v1/update", s.device(s.probe.handleUpdate))
	mux.Handle("GET /v1/apk/{versionCode}", s.device(s.probe.handleAPK))
	mux.Handle("GET /v1/launcher/update", s.device(s.launcher.handleUpdate))
	mux.Handle("GET /v1/launcher/apk/{versionCode}", s.device(s.launcher.handleAPK))
	mux.Handle("GET /v1/reports/{sha256}", s.device(s.handleReceived))
	mux.Handle("PUT /v1/reports/{sha256}", s.device(s.handleUpload))
	return s.peers(mux)
}

// peers accepts connections only from the reverse proxy (and loopback, for the health check), so that nobody on the
// LAN can bypass the proxy's TLS and its forwarded client address can be trusted.
func (s *server) peers(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		peer := peerIP(r)
		if len(s.cfg.allowedPeers) > 0 && (peer == nil || !peer.IsLoopback() && !containsIP(s.cfg.allowedPeers, peer)) {
			s.log.Warn("refused peer", "peer", r.RemoteAddr)
			writeError(w, http.StatusForbidden, "forbidden")
			return
		}
		next.ServeHTTP(w, r)
	})
}

// device requires the device key. Repeated failures from one client are refused before the key is even checked.
func (s *server) device(next http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		client := s.clientIP(r)
		if s.failures.blocked(client) {
			w.Header().Set("Retry-After", "3600")
			writeError(w, http.StatusTooManyRequests, "too many failed attempts")
			return
		}
		if !s.validKey(r.Header.Get("Authorization")) {
			s.failures.add(client)
			s.log.Warn("rejected device key", "client", client, "path", r.URL.Path)
			w.Header().Set("WWW-Authenticate", `Bearer realm="car-probe"`)
			writeError(w, http.StatusUnauthorized, "unauthorized")
			return
		}
		next(w, r)
	})
}

func (s *server) validKey(header string) bool {
	key, ok := strings.CutPrefix(header, "Bearer ")
	if !ok || key == "" {
		return false
	}
	sum := sha256.Sum256([]byte(key))
	valid := 0
	for _, h := range s.cfg.keyHashes {
		valid |= subtle.ConstantTimeCompare(sum[:], h)
	}
	return valid == 1
}

// clientIP is the address used for rate limits and logs: the proxy's X-Real-IP when the request came through an
// allowed proxy, otherwise the TCP peer.
func (s *server) clientIP(r *http.Request) string {
	peer := peerIP(r)
	if peer != nil && containsIP(s.cfg.allowedPeers, peer) {
		if real := net.ParseIP(strings.TrimSpace(r.Header.Get("X-Real-IP"))); real != nil {
			return real.String()
		}
	}
	if peer == nil {
		return r.RemoteAddr
	}
	return peer.String()
}

func peerIP(r *http.Request) net.IP {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return nil
	}
	return net.ParseIP(host)
}

func containsIP(list []net.IP, ip net.IP) bool {
	for _, candidate := range list {
		if candidate.Equal(ip) {
			return true
		}
	}
	return false
}

func parseHex32(s string) ([]byte, error) {
	b, err := hex.DecodeString(strings.ToLower(s))
	if err != nil || len(b) != sha256.Size {
		return nil, errors.New("expected a SHA-256 as 64 hex digits")
	}
	return b, nil
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeError(w http.ResponseWriter, status int, message string) {
	writeJSON(w, status, map[string]string{"error": message})
}

type failureLimiter struct {
	mu      sync.Mutex
	clients map[string]*failureWindow
	now     func() time.Time
}

type failureWindow struct {
	start time.Time
	count int
}

func newFailureLimiter() *failureLimiter {
	return &failureLimiter{clients: map[string]*failureWindow{}, now: time.Now}
}

func (f *failureLimiter) blocked(client string) bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	w := f.clients[client]
	return w != nil && f.now().Sub(w.start) < authFailureWindow && w.count >= maxAuthFailures
}

func (f *failureLimiter) add(client string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	now := f.now()
	if len(f.clients) >= maxTrackedClients {
		for k, w := range f.clients {
			if now.Sub(w.start) >= authFailureWindow {
				delete(f.clients, k)
			}
		}
	}
	w := f.clients[client]
	if w == nil || now.Sub(w.start) >= authFailureWindow {
		if len(f.clients) >= maxTrackedClients {
			return // Under a flood from many addresses the key itself is still the protection.
		}
		w = &failureWindow{start: now}
		f.clients[client] = w
	}
	w.count++
}
