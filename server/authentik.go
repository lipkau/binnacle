package main

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"slices"
	"strings"
	"sync"
	"time"
)

const (
	authentikTimeout   = 8 * time.Second
	maxAuthentikAnswer = 1 << 20
	// offline_access asks for the refresh token, profile for the groups.
	pairingScopes = "openid profile offline_access"
)

// authentik is the OAuth client of the provider that decides which cars may connect. The car never talks to it.
type authentik struct {
	issuer, clientID, clientSecret, group string
	http                                  *http.Client

	mu        sync.Mutex
	endpoints *endpoints // read from the issuer when first needed, so the server also starts without Authentik
}

type endpoints struct {
	Issuer string `json:"issuer"`
	Device string `json:"device_authorization_endpoint"`
	Token  string `json:"token_endpoint"`
}

func newAuthentik(issuer, clientID, clientSecret, group string) *authentik {
	return &authentik{issuer: issuer, clientID: clientID, clientSecret: clientSecret, group: group, http: &http.Client{
		Timeout: authentikTimeout,
		// A redirect could carry the client secret elsewhere.
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}
}

// oauthError is an answer in which Authentik names what is wrong. Every other error means that it could not be asked.
type oauthError struct{ code string }

func (e *oauthError) Error() string { return "authentik answered " + e.code }

func oauthCode(err error) string {
	var e *oauthError
	if errors.As(err, &e) {
		return e.code
	}
	return ""
}

type deviceAuthorization struct {
	DeviceCode   string `json:"device_code"`
	UserCode     string `json:"user_code"`
	Link         string `json:"verification_uri"`
	CompleteLink string `json:"verification_uri_complete"`
	ExpiresIn    int    `json:"expires_in"`
	Interval     int    `json:"interval"`
}

type tokens struct {
	Refresh string `json:"refresh_token"`
	ID      string `json:"id_token"`
}

// start asks for a code that the owner approves on another device.
func (a *authentik) start(ctx context.Context) (deviceAuthorization, error) {
	var d deviceAuthorization
	at, err := a.discover(ctx)
	if err != nil {
		return d, err
	}
	if err := a.post(ctx, at.Device, url.Values{"scope": {pairingScopes}}, &d); err != nil {
		return d, err
	}
	if d.DeviceCode == "" || d.UserCode == "" || d.Link == "" || d.ExpiresIn <= 0 {
		return d, errors.New("authentik's answer has no device code")
	}
	if d.CompleteLink == "" {
		d.CompleteLink = d.Link
	}
	if d.Interval <= 0 {
		d.Interval = 5 // RFC 8628, section 3.2
	}
	return d, nil
}

// redeem exchanges an approved device code. Until then, the error is authorization_pending.
func (a *authentik) redeem(ctx context.Context, deviceCode string) (tokens, error) {
	return a.token(ctx, url.Values{
		"grant_type":  {"urn:ietf:params:oauth:grant-type:device_code"},
		"device_code": {deviceCode},
	})
}

func (a *authentik) refresh(ctx context.Context, refreshToken string) (tokens, error) {
	return a.token(ctx, url.Values{"grant_type": {"refresh_token"}, "refresh_token": {refreshToken}})
}

func (a *authentik) token(ctx context.Context, form url.Values) (tokens, error) {
	var t tokens
	at, err := a.discover(ctx)
	if err != nil {
		return t, err
	}
	return t, a.post(ctx, at.Token, form, &t)
}

type claims struct {
	Issuer   string   `json:"iss"`
	Audience audience `json:"aud"`
	Subject  string   `json:"sub"`
	Groups   []string `json:"groups"`
}

type audience []string

func (a *audience) UnmarshalJSON(b []byte) error {
	var one string
	if json.Unmarshal(b, &one) == nil {
		*a = audience{one}
		return nil
	}
	return json.Unmarshal(b, (*[]string)(a))
}

// claims reads the ID token. Its signature isn't checked, because it came straight from Authentik's token endpoint over
// TLS, which OpenID Connect Core 3.1.3.7 accepts instead.
func (a *authentik) claims(idToken string) (claims, error) {
	var c claims
	parts := strings.Split(idToken, ".")
	if len(parts) != 3 {
		return c, errors.New("authentik sent no readable ID token")
	}
	payload, err := base64.RawURLEncoding.DecodeString(parts[1])
	if err != nil {
		return c, fmt.Errorf("ID token: %w", err)
	}
	if err := json.Unmarshal(payload, &c); err != nil {
		return c, fmt.Errorf("ID token: %w", err)
	}
	if c.Issuer != a.issuer || !slices.Contains(c.Audience, a.clientID) || c.Subject == "" {
		return c, errors.New("the ID token is for another application")
	}
	return c, nil
}

func (a *authentik) allows(c claims) bool { return slices.Contains(c.Groups, a.group) }

func (a *authentik) discover(ctx context.Context) (*endpoints, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.endpoints != nil {
		return a.endpoints, nil
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, a.issuer+".well-known/openid-configuration", nil)
	if err != nil {
		return nil, err
	}
	var e endpoints
	status, err := a.do(req, &e)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("authentik's configuration answered %d; check OIDC_ISSUER", status)
	}
	if e.Issuer != a.issuer {
		return nil, fmt.Errorf("authentik calls itself %q, not OIDC_ISSUER", e.Issuer)
	}
	for _, endpoint := range []string{e.Device, e.Token} {
		if !sameOrigin(endpoint, a.issuer) {
			return nil, fmt.Errorf("authentik names an endpoint elsewhere: %q", endpoint)
		}
	}
	a.endpoints = &e
	return a.endpoints, nil
}

func sameOrigin(a, b string) bool {
	x, err1 := url.Parse(a)
	y, err2 := url.Parse(b)
	return err1 == nil && err2 == nil && x.Scheme == y.Scheme && x.Host == y.Host
}

func (a *authentik) post(ctx context.Context, endpoint string, form url.Values, answer any) error {
	// In the body, because Basic authentication would need the credentials form-encoded first.
	form.Set("client_id", a.clientID)
	form.Set("client_secret", a.clientSecret)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, strings.NewReader(form.Encode()))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	var raw json.RawMessage
	status, err := a.do(req, &raw)
	if err != nil {
		return err
	}
	if status == http.StatusOK {
		return json.Unmarshal(raw, answer)
	}
	var problem struct {
		Error string `json:"error"`
	}
	// Only these statuses carry an OAuth error. A proxy's 502 or a 429 says nothing about the car.
	if (status == http.StatusBadRequest || status == http.StatusUnauthorized) && json.Unmarshal(raw, &problem) == nil && problem.Error != "" {
		return &oauthError{problem.Error}
	}
	return fmt.Errorf("authentik answered %d", status)
}

// do sends the request and reads the JSON answer, whatever its status.
func (a *authentik) do(req *http.Request, answer any) (int, error) {
	req.Header.Set("Accept", "application/json")
	resp, err := a.http.Do(req)
	if err != nil {
		return 0, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, maxAuthentikAnswer))
	if err != nil {
		return 0, err
	}
	if err := json.Unmarshal(body, answer); err != nil && resp.StatusCode == http.StatusOK {
		return 0, fmt.Errorf("authentik's answer is not readable: %w", err)
	}
	return resp.StatusCode, nil
}

// client names the application in stored credentials, which end when it is replaced by another.
func (a *authentik) client() string { return a.issuer + " " + a.clientID }
