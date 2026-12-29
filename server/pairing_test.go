package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

// carKey is a credential as the unit makes one.
func carKey(n int) string { return fmt.Sprintf("%043d", n) }

// pairingTest is a server that is connected to a fake Authentik, with a clock the test sets.
type pairingTest struct {
	*server
	t     *testing.T
	fake  *fakeAuthentik
	clock time.Time
}

func newPairingTest(t *testing.T, change func(*config)) *pairingTest {
	fake := newFakeAuthentik(t)
	cfg := testConfig(t)
	cfg.keyHashes = nil
	cfg.authentik = fake.client()
	cfg.maxOutage = 7 * 24 * time.Hour
	cfg.passphrase = " pässphrase 'with\" $signs\\ "
	if change != nil {
		change(&cfg)
	}
	p := &pairingTest{t: t, fake: fake, clock: time.Now()}
	p.start(cfg)
	return p
}

func (p *pairingTest) start(cfg config) {
	p.server = newTestServer(p.t, cfg)
	now := func() time.Time { return p.clock }
	p.credentials.now, p.credentials.retryWait = now, 0
	p.pairings.now = now
	for _, b := range []*budget{p.pairings.starts, p.pairings.clientStarts, p.pairings.passphrases, p.pairings.clientPassphrases} {
		b.now = now
	}
}

func (p *pairingTest) begin(key string) map[string]any {
	p.t.Helper()
	w := do(p.server, http.MethodPost, "/v1/pairing", key, nil)
	if w.Code != http.StatusCreated {
		p.t.Fatalf("got %d %s", w.Code, w.Body)
	}
	var v map[string]any
	if err := json.Unmarshal(w.Body.Bytes(), &v); err != nil {
		p.t.Fatal(err)
	}
	return v
}

// poll asks as the car does, after the interval.
func (p *pairingTest) poll(key string) (state, message string) {
	p.t.Helper()
	p.clock = p.clock.Add(5 * time.Second)
	w := do(p.server, http.MethodGet, "/v1/pairing", key, nil)
	var v struct{ State, Message string }
	if err := json.Unmarshal(w.Body.Bytes(), &v); err != nil || w.Code != http.StatusOK {
		p.t.Fatalf("got %d %s", w.Code, w.Body)
	}
	return v.State, v.Message
}

func (p *pairingTest) expect(key, state string) string {
	p.t.Helper()
	got, message := p.poll(key)
	if got != state {
		p.t.Fatalf("got %s (%s), not %s", got, message, state)
	}
	return message
}

// lets is whether the server lets the car do anything.
func (p *pairingTest) lets(key string) bool {
	return do(p.server, http.MethodGet, "/v1/update", key, nil).Code != http.StatusUnauthorized
}

func TestPhoneConnectsACar(t *testing.T) {
	p := newPairingTest(t, nil)
	v := p.begin(carKey(1))
	if v["link"] != p.fake.URL+"/device?code=000000001" || v["page"] != p.fake.URL+"/device" || v["code"] != "000000001" || v["expiresIn"] != 600.0 {
		t.Fatalf("got %v", v)
	}
	if strings.Contains(fmt.Sprint(v), "device-1") {
		t.Fatal("the car got Authentik's device code")
	}
	p.expect(carKey(1), statePending)
	if p.lets(carKey(1)) {
		t.Fatal("connected before the approval")
	}
	p.fake.approveAll()
	p.expect(carKey(1), stateConnected)
	p.expect(carKey(1), stateConnected) // the car missed the first answer
	if !p.lets(carKey(1)) {
		t.Fatal("not connected after the approval")
	}
	p.start(p.cfg)
	p.expect(carKey(1), stateConnected)
	if !p.lets(carKey(1)) {
		t.Fatal("a restart disconnects the car")
	}
}

func TestOnlyTheCarThatStartedGetsConnected(t *testing.T) {
	p := newPairingTest(t, nil)
	v := p.begin(carKey(1))
	p.begin(carKey(2))
	p.fake.set(func() { p.fake.approved["device-1"] = true })
	for _, other := range []string{carKey(3), v["code"].(string), v["link"].(string), ""} {
		p.expect(other, stateExpired)
	}
	p.expect(carKey(2), statePending)
	p.expect(carKey(1), stateConnected)
	if p.lets(carKey(2)) || p.lets(carKey(3)) {
		t.Fatal("another car got in")
	}
}

func TestAuthentikIsAskedNoMoreOftenThanItAllows(t *testing.T) {
	p := newPairingTest(t, nil)
	p.begin(carKey(1))
	const grant = "urn:ietf:params:oauth:grant-type:device_code"
	p.expect(carKey(1), statePending)
	var wg sync.WaitGroup
	for range 20 {
		wg.Go(func() { do(p.server, http.MethodGet, "/v1/pairing", carKey(1), nil) })
	}
	wg.Wait()
	if got := p.fake.count(grant); got != 1 {
		t.Fatalf("asked %d times", got)
	}
	p.fake.set(func() { p.fake.error = "slow_down" })
	p.expect(carKey(1), statePending)
	p.expect(carKey(1), statePending) // too soon now
	if got := p.fake.count(grant); got != 2 {
		t.Fatalf("asked %d times", got)
	}
	p.expect(carKey(1), statePending)
	if got := p.fake.count(grant); got != 3 {
		t.Fatalf("asked %d times", got)
	}
}

func TestPairingsThatDoNotConnect(t *testing.T) {
	for name, c := range map[string]struct {
		change  func(*fakeAuthentik)
		state   string
		message string
	}{
		"declined":             {func(f *fakeAuthentik) { f.error = "access_denied" }, stateRefused, "declined"},
		"expired at Authentik": {func(f *fakeAuthentik) { f.error = "expired_token" }, stateExpired, "expired"},
		"not in the group":     {func(f *fakeAuthentik) { f.groups = []string{} }, stateRefused, reasonGroup},
		"wrong client secret":  {func(f *fakeAuthentik) { f.secret = "changed" }, stateRefused, reasonRefused},
		// What the owner can forget in Authentik.
		"no offline_access":         {func(f *fakeAuthentik) { f.noRefresh = true }, stateRefused, "isn't set up completely"},
		"no refresh grant":          {func(f *fakeAuthentik) { f.noGrant = true }, stateRefused, "isn't set up completely"},
		"no claims in the token":    {func(f *fakeAuthentik) { f.noClaims = true }, stateRefused, "isn't set up completely"},
		"approval's answer is lost": {func(f *fakeAuthentik) { f.loseNext = true }, statePending, "can't be reached"},
	} {
		t.Run(name, func(t *testing.T) {
			p := newPairingTest(t, nil)
			p.begin(carKey(1))
			p.fake.approveAll()
			p.fake.set(func() { c.change(p.fake) })
			if message := p.expect(carKey(1), c.state); !strings.Contains(message, c.message) {
				t.Errorf("said %q", message)
			}
			if c.state != statePending {
				p.expect(carKey(1), c.state)
			} else {
				p.expect(carKey(1), stateExpired)
			}
			if p.lets(carKey(1)) {
				t.Error("connected")
			}
		})
	}
}

func TestPairingExpires(t *testing.T) {
	p := newPairingTest(t, nil)
	p.fake.set(func() { p.fake.expires = 60 })
	p.begin(carKey(1))
	p.clock = p.clock.Add(time.Minute)
	p.fake.approveAll()
	p.expect(carKey(1), stateExpired)
	p.begin(carKey(2))
	p.start(p.cfg)
	p.expect(carKey(2), stateExpired)
}

func TestOutageDuringAPairingIsNotTheEnd(t *testing.T) {
	p := newPairingTest(t, nil)
	p.begin(carKey(1))
	p.fake.set(func() { p.fake.down = true })
	if message := p.expect(carKey(1), statePending); !strings.Contains(message, "can't be reached") {
		t.Errorf("said %q", message)
	}
	p.fake.set(func() { p.fake.down = false })
	if message := p.expect(carKey(1), statePending); message != "" {
		t.Errorf("said %q", message)
	}
	p.fake.approveAll()
	p.expect(carKey(1), stateConnected)
	p.fake.set(func() { p.fake.down = true })
	if w := do(p.server, http.MethodPost, "/v1/pairing", carKey(2), nil); w.Code != http.StatusBadGateway {
		t.Errorf("start during an outage: %d", w.Code)
	}
}

func TestLostPermissionIsExplainedToTheCar(t *testing.T) {
	p := newPairingTest(t, nil)
	p.begin(carKey(1))
	p.fake.approveAll()
	p.expect(carKey(1), stateConnected)
	p.fake.set(func() { p.fake.groups = nil })
	p.clock = p.clock.Add(refreshEvery)
	p.credentials.maintain(t.Context())
	// A car that is refused for a reason must not end up blocked for guessing.
	for range maxAuthFailures + 1 {
		w := do(p.server, http.MethodGet, "/v1/update", carKey(1), nil)
		if w.Code != http.StatusUnauthorized || !strings.Contains(w.Body.String(), "isn't in the group") {
			t.Fatalf("got %d %s", w.Code, w.Body)
		}
	}
}

func TestStartsAreLimited(t *testing.T) {
	p := newPairingTest(t, func(c *config) { c.allowedPeers = mustIPs("192.0.2.1") })
	start := func(client string, n int) int {
		r := httptest.NewRequest(http.MethodPost, "/v1/pairing", nil)
		r.Header.Set("X-Real-IP", client)
		r.Header.Set("Authorization", "Bearer "+carKey(n))
		w := httptest.NewRecorder()
		p.routes().ServeHTTP(w, r)
		return w.Code
	}
	for i := range maxClientStartsPerHour {
		if got := start(fmt.Sprintf("2001:db8::%d", i), i); got != http.StatusCreated {
			t.Fatalf("start %d: %d", i, got)
		}
	}
	if got := start("2001:db8::ffff", 100); got != http.StatusTooManyRequests {
		t.Fatalf("one IPv6 network has no limit: %d", got)
	}
	for i := range maxPendingPairings - maxClientStartsPerHour {
		start(fmt.Sprintf("198.51.100.%d", i), 200+i)
	}
	if got := start("198.51.100.100", 300); got != http.StatusServiceUnavailable {
		t.Fatalf("pending pairings have no limit: %d", got)
	}
	p.clock = p.clock.Add(20 * time.Minute) // The codes expired, but not the hour.
	for i := range 20 {
		start(fmt.Sprintf("203.0.113.%d", i), 400+i)
	}
	if got := p.fake.count("device"); got != maxStartsPerHour {
		t.Fatalf("asked Authentik %d times in an hour", got)
	}
	p.clock = p.clock.Add(time.Hour)
	if got := start("2001:db8::1", 500); got != http.StatusCreated {
		t.Fatalf("still limited an hour later: %d", got)
	}
}

func (p *pairingTest) passphrase(key, passphrase, client string) int {
	b, _ := json.Marshal(map[string]string{"passphrase": passphrase})
	r := httptest.NewRequest(http.MethodPost, "/v1/passphrase", strings.NewReader(string(b)))
	r.RemoteAddr = client + ":1234"
	r.Header.Set("Authorization", "Bearer "+key)
	w := httptest.NewRecorder()
	p.routes().ServeHTTP(w, r)
	return w.Code
}

func TestPassphraseConnectsACar(t *testing.T) {
	p := newPairingTest(t, nil)
	if got := p.passphrase(carKey(1), strings.TrimSpace(p.cfg.passphrase), "198.51.100.1"); got != http.StatusForbidden || p.lets(carKey(1)) {
		t.Fatalf("a passphrase without its spaces: %d", got)
	}
	for range 2 { // The car repeats it when it missed the answer.
		if got := p.passphrase(carKey(1), p.cfg.passphrase, "198.51.100.1"); got != http.StatusCreated {
			t.Fatalf("got %d", got)
		}
	}
	if !p.lets(carKey(1)) || len(p.credentials.state.Credentials) != 1 {
		t.Fatal("not connected once")
	}
	if w := do(p.server, http.MethodDelete, "/v1/credential", carKey(1), nil); w.Code != http.StatusNoContent || p.lets(carKey(1)) {
		t.Fatalf("still connected after disconnecting: %d", w.Code)
	}
}

func TestPassphraseGuessesAreLimited(t *testing.T) {
	p := newPairingTest(t, nil)
	if got := p.passphrase(carKey(0), p.cfg.passphrase, "198.51.100.1"); got != http.StatusCreated {
		t.Fatal(got)
	}
	var mu sync.Mutex
	counts := map[int]int{}
	var wg sync.WaitGroup
	for i := range 3 * maxClientPassphrasesPerDay {
		wg.Go(func() {
			got := p.passphrase(carKey(i+1), "wrong wrong", "198.51.100.1")
			mu.Lock()
			defer mu.Unlock()
			counts[got]++
		})
	}
	wg.Wait()
	if counts[http.StatusForbidden] != maxClientPassphrasesPerDay {
		t.Fatalf("one address at once: %v", counts)
	}
	for i := range 3 * maxPassphrasesPerDay {
		counts[p.passphrase(carKey(1), "wrong wrong", fmt.Sprintf("203.0.113.%d", i))]++
	}
	if counts[http.StatusForbidden] != maxPassphrasesPerDay {
		t.Fatalf("all addresses together: %v", counts)
	}
	if got := p.passphrase(carKey(1), p.cfg.passphrase, "192.0.2.77"); got != http.StatusTooManyRequests {
		t.Fatalf("the right one after the limit: %d", got)
	}
	if !p.lets(carKey(0)) {
		t.Fatal("guessing locks out a connected car")
	}
	p.clock = p.clock.Add(24 * time.Hour)
	if got := p.passphrase(carKey(1), p.cfg.passphrase, "198.51.100.1"); got != http.StatusCreated {
		t.Fatalf("a day later: %d", got)
	}
}

func TestWaysToConnectCanBeOff(t *testing.T) {
	p := newPairingTest(t, func(c *config) { c.authentik, c.passphrase = nil, "" })
	if w := do(p.server, http.MethodPost, "/v1/pairing", carKey(1), nil); w.Code != http.StatusNotFound {
		t.Errorf("without Authentik: %d", w.Code)
	}
	if got := p.passphrase(carKey(1), "", "198.51.100.1"); got != http.StatusNotFound {
		t.Errorf("without a passphrase: %d", got)
	}
}

func TestAShortCredentialIsRefused(t *testing.T) {
	p := newPairingTest(t, nil)
	if w := do(p.server, http.MethodPost, "/v1/pairing", "short", nil); w.Code != http.StatusBadRequest {
		t.Errorf("pairing: %d", w.Code)
	}
	if got := p.passphrase("short", p.cfg.passphrase, "198.51.100.1"); got != http.StatusBadRequest {
		t.Errorf("passphrase: %d", got)
	}
}

func TestConfiguration(t *testing.T) {
	hash := strings.Repeat("ab", 32)
	oidc := map[string]string{"OIDC_ISSUER": "https://auth.example/application/o/car-probe", "OIDC_GROUP": "Car Probe", "OIDC_CLIENT_ID": "id", "OIDC_CLIENT_SECRET": "secret"}
	with := func(name, value string) map[string]string {
		m := map[string]string{}
		for k, v := range oidc {
			m[k] = v
		}
		m[name] = value
		return m
	}
	for name, c := range map[string]struct {
		env     map[string]string
		problem string
	}{
		"device key only":      {map[string]string{"DEVICE_KEY_SHA256": hash}, ""},
		"passphrase only":      {map[string]string{"PASSPHRASE": "äöüäöüäö"}, ""},
		"Authentik only":       {oidc, ""},
		"nothing":              {nil, "no car could connect"},
		"short passphrase":     {map[string]string{"PASSPHRASE": "äöüäöüä", "DEVICE_KEY_SHA256": hash}, "at least 8"},
		"no secret":            {with("OIDC_CLIENT_SECRET", ""), "needs OIDC_ISSUER"},
		"no group":             {with("OIDC_GROUP", ""), "needs OIDC_ISSUER"},
		"issuer without https": {with("OIDC_ISSUER", "http://auth.example/"), "https"},
		// What docker.config can deploy before the owner has created the application.
		"Authentik not created yet": {map[string]string{"DEVICE_KEY_SHA256": hash, "OIDC_ISSUER": "https://auth.example/", "OIDC_GROUP": "Car Probe"}, ""},
	} {
		t.Run(name, func(t *testing.T) {
			for _, k := range []string{"DEVICE_KEY_SHA256", "PASSPHRASE", "OIDC_ISSUER", "OIDC_GROUP", "OIDC_CLIENT_ID", "OIDC_CLIENT_SECRET"} {
				t.Setenv(k, c.env[k])
			}
			cfg, err := loadConfig()
			if c.problem == "" && err != nil || c.problem != "" && (err == nil || !strings.Contains(err.Error(), c.problem)) {
				t.Fatalf("got %v", err)
			}
			if err == nil && cfg.authentik != nil && cfg.authentik.issuer != "https://auth.example/application/o/car-probe/" {
				t.Fatalf("issuer %q", cfg.authentik.issuer)
			}
		})
	}
}
