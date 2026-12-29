package main

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

const (
	testClient = "client-id"
	testSecret = "client-secret"
	testGroup  = "Car Probe"
)

// fakeAuthentik behaves like the OAuth provider of authentik 2026.11: a device code works once, every refresh rotates
// the token, and using an old one ends all of them, except for the latest one within the grace period.
type fakeAuthentik struct {
	*httptest.Server
	t *testing.T

	mu        sync.Mutex
	secret    string
	groups    []string
	approved  map[string]bool // device codes, by whether someone approved them
	error     string          // answered by the token endpoint instead of anything else
	down      bool            // a proxy answers 502
	loseNext  bool            // the next refresh works, but its answer gets lost
	noClaims  bool            // "Include claims in id_token" is off
	grace     bool            // whether the latest rotated token still works
	current   string          // the valid refresh token
	previous  string          // the one before
	expires   int             // of a device code, in seconds
	calls     map[string]int  // by endpoint or grant type
	keep      bool            // refreshing gives no new token, as with a rotation threshold
	noRefresh bool            // the offline_access scope mapping is missing
	noGrant   bool            // the Refresh token grant type is off
	issued    int
}

func newFakeAuthentik(t *testing.T) *fakeAuthentik {
	f := &fakeAuthentik{t: t, secret: testSecret, groups: []string{"Family", testGroup}, approved: map[string]bool{}, grace: true, expires: 600, calls: map[string]int{}}
	f.Server = httptest.NewServer(f)
	t.Cleanup(f.Close)
	return f
}

func (f *fakeAuthentik) issuer() string { return f.URL + "/application/o/car-probe/" }

func (f *fakeAuthentik) client() *authentik {
	return newAuthentik(f.issuer(), testClient, testSecret, testGroup)
}

// set changes the fake while a server may be using it.
func (f *fakeAuthentik) set(change func()) {
	f.mu.Lock()
	defer f.mu.Unlock()
	change()
}

func (f *fakeAuthentik) count(call string) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.calls[call]
}

func (f *fakeAuthentik) approveAll() {
	f.set(func() {
		for code := range f.approved {
			f.approved[code] = true
		}
	})
}

func (f *fakeAuthentik) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	answer := func(status int, v any) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(status)
		_ = json.NewEncoder(w).Encode(v)
	}
	refuse := func(code string) {
		answer(http.StatusBadRequest, map[string]string{"error": code, "error_description": "why"})
	}
	if f.down {
		http.Error(w, "<html>Bad gateway</html>", http.StatusBadGateway)
		return
	}
	switch r.URL.Path {
	case "/application/o/car-probe/.well-known/openid-configuration":
		answer(http.StatusOK, map[string]string{
			"issuer":                        f.issuer(),
			"device_authorization_endpoint": f.URL + "/application/o/device/",
			"token_endpoint":                f.URL + "/application/o/token/",
		})
	case "/application/o/device/":
		f.calls["device"]++
		if r.PostFormValue("client_id") != testClient {
			refuse("invalid_client")
			return
		}
		if got := r.PostFormValue("scope"); got != "openid profile offline_access" {
			f.t.Errorf("scope %q", got)
		}
		n := f.calls["device"]
		code := fmt.Sprintf("device-%d", n)
		f.approved[code] = false
		answer(http.StatusOK, map[string]any{
			"device_code": code, "user_code": fmt.Sprintf("%09d", n), "verification_uri": f.URL + "/device",
			"verification_uri_complete": fmt.Sprintf("%s/device?code=%09d", f.URL, n), "expires_in": f.expires, "interval": 5,
		})
	case "/application/o/token/":
		grant := r.PostFormValue("grant_type")
		f.calls[grant]++
		if r.PostFormValue("client_id") != testClient || r.PostFormValue("client_secret") != f.secret {
			refuse("invalid_client")
			return
		}
		if f.error != "" {
			refuse(f.error)
			return
		}
		switch grant {
		case "urn:ietf:params:oauth:grant-type:device_code":
			code := r.PostFormValue("device_code")
			approved, exists := f.approved[code]
			if !exists {
				refuse("invalid_grant")
				return
			}
			if !approved {
				refuse("authorization_pending")
				return
			}
			delete(f.approved, code)
		case "refresh_token":
			token := r.PostFormValue("refresh_token")
			if f.noGrant {
				refuse("invalid_grant")
				return
			}
			if token == "" || token != f.current && !(f.grace && token == f.previous) {
				f.current, f.previous = "", "" // reuse ends the whole family
				refuse("invalid_grant")
				return
			}
			if f.keep {
				answer(http.StatusOK, map[string]string{"access_token": "unused", "id_token": f.idToken()})
				return
			}
			f.previous = token
		default:
			f.t.Errorf("grant type %q", grant)
		}
		if f.noRefresh {
			answer(http.StatusOK, map[string]string{"access_token": "unused", "id_token": f.idToken()})
			return
		}
		f.issued++
		f.current = fmt.Sprintf("refresh-%d", f.issued)
		if f.loseNext {
			f.loseNext = false
			panic(http.ErrAbortHandler)
		}
		answer(http.StatusOK, map[string]string{"access_token": "unused", "token_type": "Bearer", "refresh_token": f.current, "id_token": f.idToken()})
	default:
		http.NotFound(w, r)
	}
}

func (f *fakeAuthentik) idToken() string {
	c := map[string]any{"iss": f.issuer(), "aud": testClient, "sub": "owner", "exp": time.Now().Add(time.Hour).Unix()}
	if !f.noClaims {
		c["groups"] = f.groups
	}
	b, _ := json.Marshal(c)
	return "header." + base64.RawURLEncoding.EncodeToString(b) + ".signature"
}

func TestIDTokenMustBeForThisApplication(t *testing.T) {
	a := newAuthentik("https://auth.example/application/o/car-probe/", testClient, testSecret, testGroup)
	token := func(payload string) string {
		return "h." + base64.RawURLEncoding.EncodeToString([]byte(payload)) + ".s"
	}
	good := `{"iss":"https://auth.example/application/o/car-probe/","aud":["x","client-id"],"sub":"owner","groups":["Car Probe"]}`
	if c, err := a.claims(token(good)); err != nil || !a.allows(c) {
		t.Fatalf("refused a good token: %v", err)
	}
	for name, bad := range map[string]string{
		"other issuer":   token(strings.Replace(good, "car-probe/", "other/", 1)),
		"other audience": token(strings.Replace(good, "client-id", "other", 1)),
		"no subject":     token(strings.Replace(good, "owner", "", 1)),
		"no token":       "",
		"encrypted":      "a.b.c.d.e",
	} {
		if _, err := a.claims(bad); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
	if c, _ := a.claims(token(strings.Replace(good, "Car Probe", "car probe", 1))); a.allows(c) {
		t.Error("allows a group with another name")
	}
}

func TestAuthentikMustNotNameAnotherHost(t *testing.T) {
	mux := http.NewServeMux()
	srv := httptest.NewServer(mux)
	defer srv.Close()
	mux.HandleFunc("/.well-known/openid-configuration", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"issuer": srv.URL + "/", "device_authorization_endpoint": srv.URL + "/device", "token_endpoint": "https://elsewhere.example/token"})
	})
	if _, err := newAuthentik(srv.URL+"/", testClient, testSecret, testGroup).start(t.Context()); err == nil || !strings.Contains(err.Error(), "elsewhere") {
		t.Fatalf("got %v", err)
	}
}
