package main

import (
	"context"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"slices"
	"sync"
	"time"
)

const (
	byPhone      = "phone"
	byPassphrase = "passphrase"

	// Every connection the owner makes adds one, and a car that lost its own leaves it behind.
	maxCredentials = 10
	// A unit that lost its Wi-Fi right after the approval uses its credential only on a later drive. One that stays
	// unused for longer got lost.
	unusedLifetime = 30 * 24 * time.Hour

	refreshEvery = time.Hour
	// After an outage, or while Authentik refuses: how soon to ask again.
	refreshAgain = 5 * time.Minute
	// Authentik answers the same for a token it ended and while the provider's Refresh token grant type is off. So the
	// token is tried for another day, but not more often than usual: Authentik logs each use of an ended one.
	recoverEnded = 24 * time.Hour
	// Authentik may have rotated the token although its answer never arrived. It takes the old one for another
	// 30 seconds by default, so these attempts have to fit in there. Later, the same token would end the connection.
	refreshAttempts = 3

	reasonGroup   = "The Authentik account of this car isn't in the group that may connect cars."
	reasonEnded   = "Authentik ended this car's connection."
	reasonRefused = "Authentik doesn't accept the probe server's own sign-in at the moment."
	reasonChanged = "The group that may connect cars was changed, and Authentik hasn't confirmed this car yet."
	reasonStale   = "The probe server couldn't ask Authentik about this car for too long."
)

// passphraseRounds is what OWASP recommends for PBKDF2 with SHA-256. The tests use fewer.
var passphraseRounds = 600_000

// credential is what lets one car in. The car made it and has the only copy; here is just its hash.
type credential struct {
	Hash   []byte    `json:"hash"`
	Method string    `json:"method"`
	Issued time.Time `json:"issued"`
	Used   bool      `json:"used"`
	// Refused says why the credential isn't accepted at the moment. Empty if it is.
	Refused string `json:"refused,omitempty"`

	// For byPhone: which Authentik client and account it belongs to, the group the account was last seen in, and the
	// token to ask about them with. No token means Authentik has ended it for good, a day after Ended.
	Client  string    `json:"client,omitempty"`
	Group   string    `json:"group,omitempty"`
	Subject string    `json:"subject,omitempty"`
	Refresh string    `json:"refresh,omitempty"`
	Checked time.Time `json:"checked,omitzero"`
	Ended   time.Time `json:"ended,omitzero"`

	next time.Time
}

type credentialFile struct {
	// A slow, salted hash of the passphrase, to notice after a restart that it was changed.
	PassphraseSalt []byte        `json:"passphraseSalt,omitempty"`
	PassphraseHash []byte        `json:"passphraseHash,omitempty"`
	Credentials    []*credential `json:"credentials"`
}

type credentialStore struct {
	path      string
	log       *slog.Logger
	authentik *authentik // nil if not configured
	maxOutage time.Duration
	now       func() time.Time
	retryWait time.Duration

	mu    sync.Mutex
	state credentialFile
	// unsaved is set when the file is older than state. It must not stay so: the file would hold a used refresh token.
	unsaved bool
}

func newCredentialStore(cfg config, log *slog.Logger, a *authentik) (*credentialStore, error) {
	s := &credentialStore{path: filepath.Join(cfg.dataDir, "credentials.json"), log: log, authentik: a, maxOutage: cfg.maxOutage, now: time.Now, retryWait: 2 * time.Second}
	b, err := os.ReadFile(s.path)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	if err == nil {
		if err := json.Unmarshal(b, &s.state); err != nil {
			return nil, fmt.Errorf("%s: %w", s.path, err)
		}
	}
	for _, c := range s.state.Credentials {
		// Otherwise ask at once: whether it is still refused, or whether it is in the new group.
		if c.Refused == "" && (a == nil || c.Group == a.group) {
			c.next = c.Checked.Add(refreshEvery)
		}
	}
	if err := s.applyPassphrase(cfg.passphrase); err != nil {
		return nil, err
	}
	return s, nil
}

// applyPassphrase ends the credentials issued with another passphrase than the current one.
func (s *credentialStore) applyPassphrase(passphrase string) error {
	hash := func() ([]byte, error) {
		return pbkdf2.Key(sha256.New, passphrase, s.state.PassphraseSalt, passphraseRounds, sha256.Size)
	}
	if passphrase != "" && len(s.state.PassphraseSalt) > 0 {
		h, err := hash()
		if err != nil {
			return err
		}
		if subtle.ConstantTimeCompare(h, s.state.PassphraseHash) == 1 {
			return nil
		}
	}
	if passphrase == "" && len(s.state.PassphraseSalt) == 0 {
		return nil
	}
	s.state.PassphraseSalt, s.state.PassphraseHash = nil, nil
	if passphrase != "" {
		s.state.PassphraseSalt = make([]byte, 16)
		_, _ = rand.Read(s.state.PassphraseSalt)
		var err error
		if s.state.PassphraseHash, err = hash(); err != nil {
			return err
		}
	}
	before := len(s.state.Credentials)
	s.state.Credentials = slices.DeleteFunc(s.state.Credentials, func(c *credential) bool { return c.Method == byPassphrase })
	s.log.Info("new passphrase", "ended", before-len(s.state.Credentials))
	return s.save()
}

// save replaces the file as a whole, so a power cut leaves the old or the new one.
func (s *credentialStore) save() error {
	s.unsaved = true
	b, err := json.Marshal(s.state)
	if err != nil {
		return err
	}
	f, err := os.CreateTemp(filepath.Dir(s.path), ".credentials-*") // readable only by the server
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	_, err = f.Write(b)
	err = errors.Join(err, f.Sync(), f.Close())
	if err != nil {
		return err
	}
	if err := os.Rename(f.Name(), s.path); err != nil {
		return err
	}
	dir, err := os.Open(filepath.Dir(s.path))
	if err != nil {
		return err
	}
	defer dir.Close()
	if err := dir.Sync(); err != nil {
		return err
	}
	s.unsaved = false
	return nil
}

func hashKey(key string) []byte {
	sum := sha256.Sum256([]byte(key))
	return sum[:]
}

// issue lets a car in from now on, with the credential that has this hash. Repeating it is fine: the car asks again when
// it missed the answer.
func (s *credentialStore) issue(c credential) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.find(c.Hash) != nil {
		return nil
	}
	now := s.now()
	c.Issued = now
	if c.Method == byPhone {
		c.Checked, c.next = now, now.Add(refreshEvery)
	}
	before := s.state.Credentials
	s.state.Credentials = append(slices.Clone(before), &c)
	if n := len(s.state.Credentials) - maxCredentials; n > 0 {
		s.state.Credentials = s.state.Credentials[n:] // the oldest come first
	}
	if err := s.save(); err != nil {
		s.state.Credentials = before
		return err
	}
	return nil
}

// check reports whether the server knows this credential, and if so, why it isn't accepted at the moment.
func (s *credentialStore) check(hash []byte) (known bool, refused string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c := s.find(hash)
	if c == nil {
		return false, ""
	}
	if !c.Used {
		c.Used = true
		if err := s.save(); err != nil {
			s.log.Error("saving the credentials", "error", err)
		}
	}
	if c.Method == byPhone {
		if !s.current(c) {
			return true, reasonEnded
		}
		if c.Refused == "" && c.Group != s.authentik.group {
			return true, reasonChanged
		}
		if c.Refused == "" && s.now().Sub(c.Checked) > s.maxOutage {
			return true, reasonStale
		}
	}
	return true, c.Refused
}

// remove ends a credential, as the car asks when it disconnects.
func (s *credentialStore) remove(hash []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	c := s.find(hash)
	if c == nil && !s.unsaved { // The file may still have one whose removal couldn't be written.
		return nil
	}
	s.state.Credentials = slices.DeleteFunc(slices.Clone(s.state.Credentials), func(other *credential) bool { return other == c })
	return s.save()
}

func (s *credentialStore) find(hash []byte) *credential {
	var found *credential
	for _, c := range s.state.Credentials {
		if subtle.ConstantTimeCompare(c.Hash, hash) == 1 {
			found = c
		}
	}
	return found
}

// current is whether the credential belongs to the Authentik application that is configured now.
func (s *credentialStore) current(c *credential) bool {
	return s.authentik != nil && c.Client == s.authentik.client()
}

func (s *credentialStore) maintainEvery(ctx context.Context, every time.Duration) {
	ticker := time.NewTicker(every)
	defer ticker.Stop()
	for {
		s.maintain(ctx)
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

// maintain asks Authentik about every credential whose turn it is, also while the car is parked for weeks: a refresh
// token that nobody uses expires. Only one maintain runs at a time, so a token is never used twice at once.
func (s *credentialStore) maintain(ctx context.Context) {
	s.mu.Lock()
	now := s.now()
	unusedSince := now.Add(-unusedLifetime)
	before := len(s.state.Credentials)
	s.state.Credentials = slices.DeleteFunc(s.state.Credentials, func(c *credential) bool { return !c.Used && c.Issued.Before(unusedSince) })
	if s.unsaved || before != len(s.state.Credentials) {
		if err := s.save(); err != nil {
			s.log.Error("saving the credentials", "error", err)
		}
	}
	var due []*credential
	if !s.unsaved { // Without a writable disk, a rotated token would be lost.
		for _, c := range s.state.Credentials {
			if c.Method == byPhone && c.Refresh != "" && s.current(c) && !c.next.After(now) {
				due = append(due, c)
			}
		}
	}
	s.mu.Unlock()
	for _, c := range due {
		if ctx.Err() != nil {
			return
		}
		s.refresh(c)
	}
}

// renew uses a refresh token and returns the one to use next. While Authentik can't be reached, it tries again.
func (s *credentialStore) renew(refreshToken string) (tokens, error) {
	for attempt := 1; ; attempt++ {
		// Not tied to the car's request: once Authentik has rotated the token, the new one has to be kept.
		t, err := s.authentik.refresh(context.Background(), refreshToken)
		if err == nil && t.Refresh == "" {
			t.Refresh = refreshToken // Authentik can be set to rotate less often.
		}
		if err == nil || oauthCode(err) != "" || attempt == refreshAttempts {
			return t, err
		}
		time.Sleep(s.retryWait)
	}
}

// refresh isn't tied to the server's shutdown: once Authentik has rotated the token, the new one has to be kept.
func (s *credentialStore) refresh(c *credential) {
	t, err := s.renew(c.Refresh) // Only maintain changes Refresh.

	// If the car disconnected meanwhile, c is no longer in the state, and nothing here brings it back.
	s.mu.Lock()
	defer s.mu.Unlock()
	now := s.now()
	was := c.Refused
	if err == nil {
		if t.Refresh != c.Refresh {
			c.Refresh = t.Refresh
			// First of all. The answer may still turn out to be unreadable, and the old token is spent.
			if err := s.save(); err != nil {
				s.log.Error("saving the new refresh token", "error", err)
			}
		}
		claims, err := s.authentik.claims(t.ID)
		switch {
		case err != nil:
			s.log.Error("checking a car's permission", "error", err)
			c.Refused = reasonRefused
		case claims.Subject != c.Subject || !s.authentik.allows(claims):
			c.Refused = reasonGroup
		default:
			c.Refused, c.Group = "", s.authentik.group
		}
		c.Checked, c.Ended = now, time.Time{}
	} else {
		switch oauthCode(err) {
		case "":
			s.log.Warn("Authentik can't be asked about a car's permission; it stays as it is", "error", err)
			c.next = now.Add(refreshAgain)
			return
		case "invalid_grant":
			c.Refused = reasonEnded
			if c.Ended.IsZero() {
				c.Ended = now
			}
			if now.Sub(c.Ended) >= recoverEnded {
				c.Refresh = ""
			}
		default:
			// The provider is gone or its secret was changed. The car's token may still be good after that is fixed.
			s.log.Error("Authentik refuses the probe server", "error", err)
			c.Refused = reasonRefused
		}
	}
	c.next = now.Add(refreshEvery)
	if c.Refused != "" && c.Refused != reasonEnded {
		c.next = now.Add(refreshAgain)
	}
	if c.Refused != was {
		s.log.Info("a car's permission changed", "refused", c.Refused)
	}
	if err := s.save(); err != nil {
		s.log.Error("saving the credentials", "error", err)
	}
}
