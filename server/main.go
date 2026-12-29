// Command server collects Car Probe reports and serves updates of Car Probe and the launcher for one head unit.
//
// It has no way to list, read or delete reports over HTTP, and sends the unit nothing but answers to its requests and an
// update that the user installs by hand.
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"
	"unicode/utf8"
)

type config struct {
	addr          string
	dataDir       string
	releasesDir   string
	keyHashes     [][]byte
	passphrase    string
	authentik     *authentik    // nil if not configured
	maxOutage     time.Duration // how long Authentik may be unreachable before its cars are refused
	allowedPeers  []net.IP
	maxReport     int64
	maxStorage    int64
	maxUploadsDay int
	retention     time.Duration
}

func main() {
	healthcheck := flag.Bool("healthcheck", false, "check that the server answers on ADDR, for the container health check")
	flag.Parse()
	if *healthcheck {
		os.Exit(checkHealth(env("ADDR", ":8080")))
	}

	log := slog.New(slog.NewJSONHandler(os.Stdout, nil))
	cfg, err := loadConfig()
	if err != nil {
		log.Error("configuration", "error", err)
		os.Exit(1)
	}
	srv, err := newServer(cfg, log)
	if err != nil {
		log.Error("start", "error", err)
		os.Exit(1)
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go srv.reports.cleanEvery(ctx, time.Hour)
	maintained := make(chan struct{})
	go func() {
		srv.credentials.maintainEvery(ctx, time.Minute)
		close(maintained)
	}()

	httpServer := &http.Server{
		Addr:              cfg.addr,
		Handler:           srv.routes(),
		ReadHeaderTimeout: 10 * time.Second,
		// Uploads extend their own deadlines; everything else is small.
		ReadTimeout:  time.Minute,
		WriteTimeout: 10 * time.Minute,
		IdleTimeout:  2 * time.Minute,
	}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_ = httpServer.Shutdown(shutdown)
	}()
	log.Info("listening", "addr", cfg.addr, "probe", srv.probe.get().describe(), "launcher", srv.launcher.get().describe())
	if err := httpServer.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
		log.Error("serve", "error", err)
		os.Exit(1)
	}
	<-maintained // A refresh in progress must still save its new token.
}

func loadConfig() (config, error) {
	cfg := config{
		addr:        env("ADDR", ":8080"),
		dataDir:     env("DATA_DIR", "/data"),
		releasesDir: env("RELEASES_DIR", "/releases"),
	}
	for _, h := range splitList(os.Getenv("DEVICE_KEY_SHA256")) {
		b, err := parseHex32(h)
		if err != nil {
			return cfg, fmt.Errorf("DEVICE_KEY_SHA256: %w", err)
		}
		cfg.keyHashes = append(cfg.keyHashes, b)
	}
	if err := cfg.loadPairing(); err != nil {
		return cfg, err
	}
	if len(cfg.keyHashes) == 0 && cfg.passphrase == "" && cfg.authentik == nil {
		return cfg, errors.New("no car could connect: set PASSPHRASE, or OIDC_CLIENT_ID and OIDC_CLIENT_SECRET")
	}
	for _, p := range splitList(os.Getenv("ALLOWED_PEERS")) {
		ip := net.ParseIP(p)
		if ip == nil {
			return cfg, fmt.Errorf("ALLOWED_PEERS: %q is not an IP address", p)
		}
		cfg.allowedPeers = append(cfg.allowedPeers, ip)
	}
	var err error
	reportMB, err := envInt("MAX_REPORT_MB", 256)
	if err != nil {
		return cfg, err
	}
	storageMB, err := envInt("MAX_STORAGE_MB", 5120)
	if err != nil {
		return cfg, err
	}
	if cfg.maxUploadsDay, err = envInt("MAX_UPLOADS_PER_DAY", 20); err != nil {
		return cfg, err
	}
	days, err := envInt("RETENTION_DAYS", 90)
	if err != nil {
		return cfg, err
	}
	cfg.maxReport = int64(reportMB) << 20
	cfg.maxStorage = int64(storageMB) << 20
	cfg.retention = time.Duration(days) * 24 * time.Hour
	return cfg, nil
}

// loadPairing reads the two ways to connect a car. Each is off while its secrets are empty, so OIDC_ISSUER and
// OIDC_GROUP can be deployed before the Authentik application exists.
func (cfg *config) loadPairing() error {
	cfg.passphrase = os.Getenv("PASSPHRASE")
	if cfg.passphrase != "" && utf8.RuneCountInString(cfg.passphrase) < minPassphrase {
		return fmt.Errorf("PASSPHRASE needs at least %d characters", minPassphrase)
	}
	if !utf8.ValidString(cfg.passphrase) {
		return errors.New("PASSPHRASE is not valid UTF-8, so no car could send it")
	}
	days, err := envInt("OIDC_MAX_OUTAGE_DAYS", 7)
	if err != nil {
		return err
	}
	cfg.maxOutage = time.Duration(days) * 24 * time.Hour
	id, secret := os.Getenv("OIDC_CLIENT_ID"), os.Getenv("OIDC_CLIENT_SECRET")
	if id == "" && secret == "" {
		return nil
	}
	issuer, group := os.Getenv("OIDC_ISSUER"), os.Getenv("OIDC_GROUP")
	if id == "" || secret == "" || group == "" {
		return errors.New("connecting with Authentik needs OIDC_ISSUER, OIDC_GROUP, OIDC_CLIENT_ID and OIDC_CLIENT_SECRET")
	}
	if u, err := url.Parse(issuer); err != nil || u.Scheme != "https" || u.Host == "" {
		return fmt.Errorf("OIDC_ISSUER must be an https address, not %q", issuer)
	}
	cfg.authentik = newAuthentik(strings.TrimSuffix(issuer, "/")+"/", id, secret, group)
	return nil
}

func env(name, fallback string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return fallback
}

func envInt(name string, fallback int) (int, error) {
	v := os.Getenv(name)
	if v == "" {
		return fallback, nil
	}
	n, err := strconv.Atoi(v)
	if err != nil || n <= 0 {
		return 0, fmt.Errorf("%s must be a positive whole number, not %q", name, v)
	}
	return n, nil
}

func splitList(s string) []string {
	var out []string
	for _, part := range strings.Split(s, ",") {
		if part = strings.TrimSpace(part); part != "" {
			out = append(out, part)
		}
	}
	return out
}

func checkHealth(addr string) int {
	_, port, err := net.SplitHostPort(addr)
	if err != nil {
		return 1
	}
	client := http.Client{Timeout: 3 * time.Second}
	resp, err := client.Get("http://127.0.0.1:" + port + "/healthz")
	if err != nil {
		return 1
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return 1
	}
	return 0
}
