package main

import (
	"fmt"
	"io"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// storeTest is a credential store with a clock the test sets, and one connected car.
type storeTest struct {
	*credentialStore
	t     *testing.T
	cfg   config
	fake  *fakeAuthentik
	clock time.Time
	key   string
	group string // OIDC_GROUP
}

func newStoreTest(t *testing.T) *storeTest {
	s := &storeTest{t: t, cfg: config{dataDir: t.TempDir(), passphrase: "correct horse", maxOutage: 7 * 24 * time.Hour}, fake: newFakeAuthentik(t), group: testGroup, clock: time.Now()}
	s.restart()
	d, err := s.authentik.start(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	s.fake.approveAll()
	tok, err := s.authentik.redeem(t.Context(), d.DeviceCode)
	if err != nil {
		t.Fatal(err)
	}
	s.key = "test-credential"
	if err := s.issue(credential{Hash: hashKey(s.key), Method: byPhone, Client: s.authentik.client(), Group: testGroup, Subject: "owner", Refresh: tok.Refresh}); err != nil {
		t.Fatal(err)
	}
	s.accepted("just issued")
	return s
}

func (s *storeTest) restart() {
	s.t.Helper()
	a := s.fake.client()
	a.group = s.group
	store, err := newCredentialStore(s.cfg, slog.New(slog.NewTextHandler(io.Discard, nil)), a)
	if err != nil {
		s.t.Fatal(err)
	}
	store.now = func() time.Time { return s.clock }
	store.retryWait = 0
	s.credentialStore = store
}

func (s *storeTest) connect(key string) {
	s.t.Helper()
	if err := s.issue(credential{Hash: hashKey(key), Method: byPassphrase}); err != nil {
		s.t.Fatal(err)
	}
}

// after lets time pass and Authentik be asked if it is time to.
func (s *storeTest) after(d time.Duration) {
	s.clock = s.clock.Add(d)
	s.maintain(s.t.Context())
}

func (s *storeTest) accepted(when string) {
	s.t.Helper()
	if known, refused := s.check(hashKey(s.key)); !known || refused != "" {
		s.t.Fatalf("%s: known %v, refused %q", when, known, refused)
	}
}

func (s *storeTest) refused(when, why string) {
	s.t.Helper()
	if known, refused := s.check(hashKey(s.key)); !known || refused != why {
		s.t.Fatalf("%s: known %v, refused %q", when, known, refused)
	}
}

func TestParkedCarStaysConnected(t *testing.T) {
	s := newStoreTest(t)
	for range 50 {
		s.after(refreshEvery)
		s.restart() // Each new token has to be on the disk: the one before is spent.
	}
	s.accepted("after many refreshes and restarts")
	if got := s.fake.count("refresh_token"); got != 50 {
		t.Fatalf("asked %d times", got)
	}
	s.after(refreshEvery / 2)
	if got := s.fake.count("refresh_token"); got != 50 {
		t.Fatal("asked again too soon")
	}
}

func TestLostGroupEndsAccessUntilItIsBack(t *testing.T) {
	s := newStoreTest(t)
	s.fake.set(func() { s.fake.groups = []string{"Family"} })
	s.after(refreshEvery)
	s.refused("without the group", reasonGroup)
	s.restart()
	s.refused("after a restart", reasonGroup)
	s.fake.set(func() { s.fake.groups = []string{testGroup} })
	s.after(refreshAgain)
	s.accepted("with the group again")
}

func TestClaimsMissingFromTheIDTokenEndAccess(t *testing.T) {
	s := newStoreTest(t)
	s.fake.set(func() { s.fake.noClaims = true })
	s.after(refreshEvery)
	s.refused("without claims", reasonGroup)
}

func TestRevokedTokenEndsAccessForGood(t *testing.T) {
	s := newStoreTest(t)
	s.fake.set(func() { s.fake.current, s.fake.previous = "", "" })
	s.after(refreshEvery)
	s.refused("after Authentik revoked it", reasonEnded)
	for range 3 * 24 {
		s.after(refreshEvery)
		s.restart()
	}
	s.refused("days later", reasonEnded)
	if got := s.fake.count("refresh_token"); got > 26 {
		t.Fatalf("asked %d times about a token that is gone", got)
	}
}

// Authentik answers this like a revoked token.
func TestRefreshGrantSwitchedOffAndOn(t *testing.T) {
	s := newStoreTest(t)
	s.fake.set(func() { s.fake.noGrant = true })
	s.after(refreshEvery)
	s.refused("without the grant type", reasonEnded)
	s.after(refreshEvery)
	s.fake.set(func() { s.fake.noGrant = false })
	s.after(refreshEvery)
	s.accepted("with the grant type again")
}

func TestAnotherGroupHasToBeConfirmed(t *testing.T) {
	s := newStoreTest(t)
	s.after(refreshEvery)
	s.fake.set(func() { s.fake.down = true })
	s.group = "Owners"
	s.restart()
	s.after(time.Minute)
	s.refused("in an outage", reasonChanged)
	s.fake.set(func() { s.fake.down = false })
	s.after(refreshAgain)
	s.refused("not in the new group", reasonGroup)
	s.fake.set(func() { s.fake.groups = []string{"Owners"} })
	s.after(refreshAgain)
	s.accepted("in the new group")
}

func TestFailedRemovalIsNotReportedAsDone(t *testing.T) {
	if os.Getuid() == 0 {
		t.Skip("root may write anywhere")
	}
	s := newStoreTest(t)
	if err := os.Chmod(s.cfg.dataDir, 0o500); err != nil {
		t.Fatal(err)
	}
	for range 2 {
		if s.remove(hashKey(s.key)) == nil {
			t.Fatal("says it is gone, but a restart brings it back")
		}
	}
	if err := os.Chmod(s.cfg.dataDir, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := s.remove(hashKey(s.key)); err != nil {
		t.Fatal(err)
	}
	s.restart()
	if known, _ := s.check(hashKey(s.key)); known {
		t.Fatal("back after a restart")
	}
}

func TestOutageKeepsTheCarConnected(t *testing.T) {
	s := newStoreTest(t)
	s.fake.set(func() { s.fake.down = true })
	for range 6 * 24 {
		s.after(refreshEvery)
	}
	s.restart()
	s.accepted("six days into an outage")
	s.after(2 * 24 * time.Hour)
	s.refused("after eight days", reasonStale)
	s.fake.set(func() { s.fake.down = false })
	s.after(refreshAgain)
	s.accepted("after the outage")
	s.fake.set(func() { s.fake.down = true })
	s.after(refreshEvery)
	s.fake.set(func() { s.fake.down = false; s.fake.groups = nil })
	s.after(refreshAgain)
	s.refused("asked soon after the outage", reasonGroup)
}

// Changing the client secret in Authentik first and here later must not cost the owner a new approval.
func TestWrongClientSecretRefusesOnlyUntilItIsFixed(t *testing.T) {
	s := newStoreTest(t)
	s.fake.set(func() { s.fake.secret = "changed" })
	s.after(refreshEvery)
	s.refused("with the old secret", reasonRefused)
	s.fake.set(func() { s.fake.secret = testSecret })
	s.after(refreshAgain)
	s.accepted("with the right secret")
}

func TestLostAnswerIsAskedForAgain(t *testing.T) {
	s := newStoreTest(t)
	s.fake.set(func() { s.fake.loseNext = true })
	s.after(refreshEvery)
	s.accepted("after a lost answer")
	s.fake.set(func() { s.fake.grace = false })
	s.after(refreshEvery)
	s.accepted("the token kept is the newest one")
}

// The car disconnects while Authentik is being asked about it.
func TestRefreshDoesNotBringBackARemovedCredential(t *testing.T) {
	s := newStoreTest(t)
	c := s.state.Credentials[0]
	if err := s.remove(hashKey(s.key)); err != nil {
		t.Fatal(err)
	}
	s.refresh(c)
	s.restart()
	if known, _ := s.check(hashKey(s.key)); known {
		t.Fatal("back after it was removed")
	}
}

func TestTokenStaysWithoutAReplacement(t *testing.T) {
	s := newStoreTest(t)
	s.fake.set(func() { s.fake.keep = true })
	for range 3 {
		s.after(refreshEvery)
		s.restart()
	}
	s.accepted("with a rotation threshold")
}

func TestAnotherAuthentikApplicationEndsAccess(t *testing.T) {
	s := newStoreTest(t)
	s.authentik.clientID = "another"
	s.refused("with another client", reasonEnded)
	s.authentik = nil
	s.refused("without Authentik", reasonEnded)
}

func TestFailedWriteIsRepeatedBeforeTheNextRefresh(t *testing.T) {
	if os.Getuid() == 0 {
		t.Skip("root may write anywhere")
	}
	s := newStoreTest(t)
	s.fake.set(func() { s.fake.grace = false })
	if err := os.Chmod(s.cfg.dataDir, 0o500); err != nil {
		t.Fatal(err)
	}
	s.after(refreshEvery) // The token rotates, but the new one can't be written.
	s.after(refreshEvery)
	if got := s.fake.count("refresh_token"); got != 1 {
		t.Fatalf("rotated %d times without a disk to keep the token on", got)
	}
	if err := os.Chmod(s.cfg.dataDir, 0o700); err != nil {
		t.Fatal(err)
	}
	s.after(time.Minute)
	s.restart()
	s.after(refreshEvery)
	s.accepted("after the disk is back")
}

func TestChangedPassphraseEndsItsCredentials(t *testing.T) {
	s := newStoreTest(t)
	phone := s.key
	key := "typed"
	s.connect(key)
	s.key = key
	s.accepted("just issued")
	s.restart()
	s.accepted("after a restart with the same passphrase")
	for _, passphrase := range []string{"another one", ""} {
		s.cfg.passphrase = passphrase
		s.restart()
		if known, _ := s.check(hashKey(key)); known {
			t.Fatalf("still accepted with the passphrase %q", passphrase)
		}
	}
	s.key = phone
	s.accepted("the phone's approval doesn't depend on the passphrase")
}

func TestUnusedAndOldCredentialsGo(t *testing.T) {
	s := newStoreTest(t)
	const lost = "lost"
	s.connect(lost)
	s.after(unusedLifetime + time.Minute)
	if known, _ := s.check(hashKey(lost)); known {
		t.Fatal("a credential that never reached the car stays")
	}
	s.accepted("one in use stays")
	for i := range maxCredentials {
		s.connect(fmt.Sprint("car ", i))
	}
	if known, _ := s.check(hashKey(s.key)); known || len(s.state.Credentials) != maxCredentials {
		t.Fatal("the oldest doesn't make room")
	}
}

func TestStoredFileHoldsNoCredential(t *testing.T) {
	s := newStoreTest(t)
	path := filepath.Join(s.cfg.dataDir, "credentials.json")
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(b), s.key) || strings.Contains(string(b), s.cfg.passphrase) {
		t.Fatal("the file holds a secret of the car or the owner")
	}
	if info, _ := os.Stat(path); info.Mode().Perm() != 0o600 {
		t.Fatalf("others may read the refresh token: %v", info.Mode())
	}
	if err := os.WriteFile(path, []byte("{"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := newCredentialStore(s.cfg, s.log, nil); err == nil {
		t.Fatal("started with an unreadable file, which would forget every car")
	}
}
