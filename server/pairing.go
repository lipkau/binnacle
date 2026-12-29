package main

import (
	"context"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"regexp"
	"sync"
	"time"
)

const (
	minPassphrase = 8

	// Authentik counts every start as the probe server's own and allows 20 an hour, so this has to stay below.
	maxStartsPerHour       = 15
	maxClientStartsPerHour = 6
	maxPendingPairings     = 10
	maxPairingTime         = 30 * time.Minute

	// The passphrase can be guessed, so all addresses together get few attempts: about 11,000 a year.
	maxPassphrasesPerDay       = 30
	maxClientPassphrasesPerDay = 10
)

// Where a pairing stands, as the car is told.
const (
	statePending   = "pending"
	stateConnected = "connected"
	stateRefused   = "refused"
	stateExpired   = "expired"
)

// newCredential is what the unit makes: 32 random bytes as base64url. A shorter one could be guessed.
var newCredential = regexp.MustCompile(`^[A-Za-z0-9_-]{43}$`)

// pairings are the connections that wait for the owner's approval in Authentik. A pairing belongs to the car that knows
// the credential it was started with; the code and the link the owner sees are not enough to ask about it. They are kept
// in memory: after a restart, the car starts again.
type pairings struct {
	authentik   *authentik
	credentials *credentialStore
	log         *slog.Logger
	now         func() time.Time

	starts, clientStarts           *budget
	passphrases, clientPassphrases *budget

	mu      sync.Mutex
	pending map[string]*pairing // by the hash of the credential
}

type pairing struct {
	hash       []byte
	deviceCode string
	deadline   time.Time

	mu       sync.Mutex // held while Authentik is asked, so that only one request does
	interval time.Duration
	nextAsk  time.Time
	state    string
	message  string
}

func newPairings(a *authentik, credentials *credentialStore, log *slog.Logger) *pairings {
	return &pairings{
		authentik: a, credentials: credentials, log: log, now: time.Now, pending: map[string]*pairing{},
		starts: newBudget(maxStartsPerHour, time.Hour), clientStarts: newBudget(maxClientStartsPerHour, time.Hour),
		passphrases: newBudget(maxPassphrasesPerDay, 24*time.Hour), clientPassphrases: newBudget(maxClientPassphrasesPerDay, 24*time.Hour),
	}
}

// handleStartPairing asks Authentik for a code. The car sends the credential it made for itself, which becomes valid
// only when the owner approves.
func (s *server) handleStartPairing(w http.ResponseWriter, r *http.Request) {
	p := s.pairings
	key := bearer(r)
	if !newCredential.MatchString(key) {
		writeError(w, http.StatusBadRequest, "send a new credential")
		return
	}
	if p.authentik == nil {
		writeError(w, http.StatusNotFound, "This server isn't set up for connecting with a phone.")
		return
	}
	client := s.clientIP(r)
	if !p.clientStarts.take(network(client)) || !p.starts.take("") {
		s.log.Warn("too many pairings started", "client", client)
		w.Header().Set("Retry-After", "3600")
		writeError(w, http.StatusTooManyRequests, "Too many attempts to connect. Try again in an hour, or use the passphrase.")
		return
	}
	d, err := p.authentik.start(r.Context())
	if err == nil && (!sameOrigin(d.Link, p.authentik.issuer) || !sameOrigin(d.CompleteLink, p.authentik.issuer)) {
		err = fmt.Errorf("authentik names a link elsewhere: %q", d.Link)
	}
	if err != nil {
		s.log.Error("starting a pairing", "error", err)
		writeError(w, http.StatusBadGateway, "Authentik didn't answer as expected. Try again later, or use the passphrase.")
		return
	}
	expires := min(time.Duration(d.ExpiresIn)*time.Second, maxPairingTime)
	if !p.add(&pairing{hash: hashKey(key), deviceCode: d.DeviceCode, deadline: p.now().Add(expires), interval: time.Duration(d.Interval) * time.Second, state: statePending}) {
		writeError(w, http.StatusServiceUnavailable, "Too many cars are being connected. Try again in a few minutes.")
		return
	}
	s.log.Info("pairing started", "client", client)
	writeJSON(w, http.StatusCreated, map[string]any{
		"code": d.UserCode, "page": d.Link, "link": d.CompleteLink, "expiresIn": int(expires.Seconds()), "interval": d.Interval,
	})
}

func (p *pairings) add(n *pairing) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	for id, old := range p.pending {
		// The car may still ask how it ended.
		if p.now().After(old.deadline.Add(5 * time.Minute)) {
			delete(p.pending, id)
		}
	}
	id := hex.EncodeToString(n.hash)
	if p.pending[id] != nil || len(p.pending) >= maxPendingPairings {
		return false
	}
	p.pending[id] = n
	return true
}

// handlePairing tells the car how its pairing stands.
func (s *server) handlePairing(w http.ResponseWriter, r *http.Request) {
	hash := hashKey(bearer(r))
	s.pairings.mu.Lock()
	p := s.pairings.pending[hex.EncodeToString(hash)]
	s.pairings.mu.Unlock()
	state, message := stateExpired, "The server restarted or the code expired."
	if p != nil {
		state, message = s.pairings.ask(p)
	} else if known, _ := s.credentials.check(hash); known {
		state, message = stateConnected, "" // The server restarted after the approval.
	}
	writeJSON(w, http.StatusOK, map[string]string{"state": state, "message": message})
}

// ask asks Authentik whether the owner has approved, as often as Authentik allows.
func (p *pairings) ask(n *pairing) (state, message string) {
	if !n.mu.TryLock() {
		return statePending, ""
	}
	defer n.mu.Unlock()
	now := p.now()
	if n.state == statePending && !now.Before(n.deadline) {
		n.state, n.message = stateExpired, "The code expired."
	}
	if n.state != statePending || now.Before(n.nextAsk) {
		return n.state, n.message
	}
	n.nextAsk = now.Add(n.interval)
	// Not tied to the car's request: an approved code works once, also when the car has hung up.
	t, err := p.authentik.redeem(context.Background(), n.deviceCode)
	switch code := oauthCode(err); {
	case err == nil:
		n.state, n.message = p.approve(n, t)
		p.log.Info("pairing approved", "state", n.state, "message", n.message)
	case code == "authorization_pending":
		n.message = ""
	case code == "slow_down":
		n.interval += 5 * time.Second // RFC 8628, section 3.5
		n.nextAsk = now.Add(n.interval)
	case code == "":
		p.log.Warn("asking about a pairing", "error", err)
		n.message = "Authentik can't be reached at the moment. Still trying."
	case code == "access_denied":
		n.state, n.message = stateRefused, "The connection was declined on the phone."
	case code == "expired_token" || code == "invalid_grant":
		n.state, n.message = stateExpired, "The code expired."
	default:
		p.log.Error("Authentik refuses the probe server", "error", err)
		n.state, n.message = stateRefused, reasonRefused
	}
	return n.state, n.message
}

// approve lets the car in if the account may connect one and the server will be able to check that again later.
func (p *pairings) approve(n *pairing, t tokens) (state, message string) {
	const incomplete = "Authentik's provider for Car Probe isn't set up completely. The probe server's log says what is missing."
	if t.Refresh == "" {
		p.log.Error("Authentik sent no refresh token: add the offline_access scope mapping to the provider")
		return stateRefused, incomplete
	}
	// Without the refresh grant, the connection would end within the hour. Better to find out now.
	t, err := p.credentials.renew(t.Refresh)
	if code := oauthCode(err); code != "" {
		p.log.Error("Authentik doesn't refresh: enable the Refresh token grant type on the provider", "error", err)
		return stateRefused, incomplete
	}
	if err != nil {
		p.log.Error("checking a new pairing", "error", err)
		return stateExpired, "Authentik stopped answering."
	}
	c, err := p.authentik.claims(t.ID)
	if err != nil {
		p.log.Error("checking a new pairing", "error", err)
		return stateRefused, incomplete
	}
	if !p.authentik.allows(c) {
		if c.Groups == nil {
			p.log.Error("the ID token has no groups: add the profile scope mapping to the provider and include claims in the ID token")
			return stateRefused, incomplete
		}
		return stateRefused, reasonGroup
	}
	err = p.credentials.issue(credential{Hash: n.hash, Method: byPhone, Client: p.authentik.client(), Group: p.authentik.group, Subject: c.Subject, Refresh: t.Refresh})
	if err != nil {
		p.log.Error("saving a new credential", "error", err)
		return stateRefused, "The server couldn't save the connection."
	}
	return stateConnected, ""
}

// handlePassphrase lets the car in if it sends the right passphrase. That is in the body, because a header can't carry
// every character.
func (s *server) handlePassphrase(w http.ResponseWriter, r *http.Request) {
	p := s.pairings
	key := bearer(r)
	if !newCredential.MatchString(key) {
		writeError(w, http.StatusBadRequest, "send a new credential")
		return
	}
	if s.cfg.passphrase == "" {
		writeError(w, http.StatusNotFound, "This server has no passphrase.")
		return
	}
	var body struct {
		Passphrase string `json:"passphrase"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<10)).Decode(&body); err != nil || body.Passphrase == "" {
		writeError(w, http.StatusBadRequest, "send the passphrase as JSON")
		return
	}
	client := s.clientIP(r)
	// Counted before comparing, so that many attempts at once don't get past the limit.
	if !p.clientPassphrases.take(network(client)) || !p.passphrases.take("") {
		s.log.Warn("too many passphrases", "client", client)
		w.Header().Set("Retry-After", "86400")
		writeError(w, http.StatusTooManyRequests, "Too many wrong passphrases. Try again tomorrow, or connect with your phone.")
		return
	}
	if subtle.ConstantTimeCompare(hashKey(body.Passphrase), hashKey(s.cfg.passphrase)) != 1 {
		s.log.Warn("wrong passphrase", "client", client)
		writeError(w, http.StatusForbidden, "That isn't the passphrase.")
		return
	}
	p.clientPassphrases.giveBack(network(client))
	p.passphrases.giveBack("")
	if err := s.credentials.issue(credential{Hash: hashKey(key), Method: byPassphrase}); err != nil {
		s.log.Error("saving a new credential", "error", err)
		writeError(w, http.StatusInternalServerError, "The server couldn't save the connection.")
		return
	}
	s.log.Info("connected with the passphrase", "client", client)
	writeJSON(w, http.StatusCreated, map[string]string{"state": stateConnected})
}

// handleDisconnect ends the credential it is called with. It says nothing about whether there was one.
func (s *server) handleDisconnect(w http.ResponseWriter, r *http.Request) {
	if err := s.credentials.remove(hashKey(bearer(r))); err != nil {
		s.log.Error("removing a credential", "error", err)
		writeError(w, http.StatusInternalServerError, "The server couldn't end the connection.")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// network is what the limits count as one client. An IPv6 user has a whole /64 of addresses.
func network(client string) string {
	ip := net.ParseIP(client)
	if ip == nil || ip.To4() != nil {
		return client
	}
	return ip.Mask(net.CIDRMask(64, 128)).String()
}

// budget allows a number of attempts in any period of the given length, separately for each key.
type budget struct {
	max    int
	period time.Duration
	now    func() time.Time

	mu    sync.Mutex
	taken map[string][]time.Time
}

func newBudget(limit int, period time.Duration) *budget {
	return &budget{max: limit, period: period, now: time.Now, taken: map[string][]time.Time{}}
}

func (b *budget) take(key string) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	now := b.now()
	if len(b.taken) >= maxTrackedClients {
		for k := range b.taken {
			b.recent(k, now)
		}
	}
	times := b.recent(key, now)
	if times == nil && len(b.taken) >= maxTrackedClients {
		return true // Under a flood from many addresses, the limit for all of them together is the protection.
	}
	if len(times) >= b.max {
		return false
	}
	b.taken[key] = append(times, now)
	return true
}

func (b *budget) giveBack(key string) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if n := len(b.taken[key]); n > 0 {
		b.taken[key] = b.taken[key][:n-1]
	}
}

// recent forgets the attempts that no longer count and returns the others.
func (b *budget) recent(key string, now time.Time) []time.Time {
	times := b.taken[key]
	for len(times) > 0 && now.Sub(times[0]) >= b.period {
		times = times[1:]
	}
	if len(times) == 0 {
		delete(b.taken, key)
		return nil
	}
	b.taken[key] = times
	return times
}
