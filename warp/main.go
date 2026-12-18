// warp runs a userspace Cloudflare WARP (WireGuard) tunnel and exposes it as a local
// HTTP proxy, so only the app's traffic goes through it and no VPN permission is needed.
//
// Usage: warp <stateDir>
// Prints "READY <port>" once traffic flows through WARP, or "FAIL <reason>" and exits.
// On Android, exits when its parent app process disappears; Windows uses stdin closure.
package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"runtime"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/curve25519"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

type account struct {
	PrivateKey string `json:"private_key"`
	PeerKey    string `json:"peer_key"`
	V4         string `json:"v4"`
	V6         string `json:"v6"`
	Endpoint   string `json:"endpoint"`
}

// endpointFallbacks keeps the last successful endpoint out of the parallel retry set.
func endpointFallbacks(last string) []string {
	out := make([]string, 0, len(endpoints))
	for _, ep := range endpoints {
		if ep != last {
			out = append(out, ep)
		}
	}
	return out
}

// WARP answers on many UDP ports; ISPs that block 2408 usually miss the others.
var endpoints = []string{
	"162.159.192.1:2408", "162.159.192.1:500", "162.159.192.1:1701", "162.159.192.1:4500",
	"162.159.195.1:2408", "162.159.193.1:854", "162.159.192.1:894", "162.159.195.1:908",
}

func main() {
	if len(os.Args) < 2 {
		fail("usage: warp <stateDir>")
	}
	// Tie the helper lifetime to the Android app process. Some Android devices hand
	// child processes closed/unreadable stdin, so stdin monitoring can kill WARP
	// immediately even while the app is still alive.
	go func() {
		if runtime.GOOS == "windows" {
			io.Copy(io.Discard, os.Stdin)
			os.Exit(0)
		}
		parent := os.Getppid()
		for range time.Tick(2 * time.Second) {
			if os.Getppid() != parent {
				os.Exit(0)
			}
		}
	}()
	// Static Linux builds don't know Android's CA store (moved into the Conscrypt APEX on Android 14)
	if os.Getenv("SSL_CERT_DIR") == "" {
		os.Setenv("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts")
	}

	profileName := strings.TrimSpace(os.Getenv("WARP_DNS_PROFILE"))
	if profileName == "" {
		profileName = "Automatic (WARP default)"
	}
	log("selected WARP DNS profile: " + profileName)
	addDNS(os.Getenv("WARP_DNS")) // custom public resolvers are used first for bootstrap registration

	path := filepath.Join(os.Args[1], "warp.json")
	acc, err := load(path)
	if err != nil {
		if acc, err = registerRetry(); err != nil {
			fail("register: " + err.Error())
		}
		save(path, acc)
	}
	log("account ok, starting tunnel")
	tnet, ep, err := up(acc)
	if err != nil {
		fail(err.Error())
	}
	if ep != acc.Endpoint {
		acc.Endpoint = ep
		save(path, acc)
	}

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		fail(err.Error())
	}
	fmt.Printf("READY %d\n", ln.Addr().(*net.TCPAddr).Port)
	px := &proxy{tnet: tnet, dns: tunnelDNS(os.Getenv("WARP_TUN_DNS"))}
	if strings.EqualFold(strings.TrimSpace(os.Getenv("WARP_TUN_DNS_MODE")), "ublockdns") {
		px.userDNS = &userDNS{tnet: tnet, bootstrap: px.dns}
		log("user DNS mode: uBlockDNS DoT primary, DoH fallback; bootstrap DNS is separate")
	}
	tr := &http.Transport{DialContext: px.dialPublic, MaxIdleConnsPerHost: 8, IdleConnTimeout: 60 * time.Second}
	px.rp = &httputil.ReverseProxy{
		Director: func(*http.Request) {},
		Transport: tr,
		FlushInterval: -1,
		// Never let an origin forge the private marker consumed by the Android fallback.
		ModifyResponse: stripWarpTransportMarker,
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			target := r.URL.Host
			if target == "" {
				target = r.Host
			}
			writeWarpTransportFailure(w, target, err)
		},
	}
	http.Serve(ln, px)
}

func fail(msg string) {
	fmt.Println("FAIL " + strings.ReplaceAll(msg, "\n", " "))
	os.Exit(1)
}

func load(path string) (*account, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	var a account
	if err := json.Unmarshal(b, &a); err != nil || a.PrivateKey == "" {
		return nil, errors.New("bad state")
	}
	return &a, nil
}

func save(path string, a *account) {
	b, _ := json.Marshal(a)
	os.WriteFile(path, b, 0o600)
}

// errRateLimited: Cloudflare limits WARP sign-ups per network address (many phones share one address on a mobile network, and
// retrying only keeps the limit going), so a 429 is final for this start.
var errRateLimited = errors.New("Cloudflare is limiting new WARP sign-ups from your network (HTTP 429): try again later, or on another connection")

// registerRetry signs up, up to three tries (a slow or flaky network often fails the first), each one asking every DNS source
// and every address at once (resolve.go). Worst case about 40 s before it gives up.
func registerRetry() (*account, error) {
	var err error
	for try := 1; try <= 3; try++ {
		var acc *account
		if acc, err = register(12 * time.Second); err == nil {
			return acc, nil
		}
		log(fmt.Sprintf("sign-up try %d of 3: %s", try, short(err)))
		verbose.Store(false)
		if errors.Is(err, errRateLimited) {
			return nil, err
		}
		if try < 3 {
			time.Sleep(time.Duration(try) * time.Second)
		}
	}
	return nil, err
}

// register creates a free WARP device the same way the 1.1.1.1 app does.
func register(timeout time.Duration) (*account, error) {
	priv := make([]byte, 32)
	rand.Read(priv)
	priv[0] &= 248
	priv[31] = priv[31]&127 | 64
	pub, err := curve25519.X25519(priv, curve25519.Basepoint)
	if err != nil {
		return nil, err
	}
	body, _ := json.Marshal(map[string]any{
		"key": base64.StdEncoding.EncodeToString(pub), "install_id": "", "fcm_token": "",
		"tos": time.Now().UTC().Format("2006-01-02T15:04:05.000Z"), "model": "PC", "type": "Android", "locale": "en_US",
	})
	req, _ := http.NewRequest("POST", "https://api.cloudflareclient.com/v0a2158/reg", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", "okhttp/3.12.1")
	req.Header.Set("CF-Client-Version", "a-6.11-2158")
	resp, err := (&http.Client{Timeout: timeout, Transport: &http.Transport{DialTLSContext: dialAPI, ForceAttemptHTTP2: true, DisableKeepAlives: true}}).Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(resp.Body)
	if resp.StatusCode == http.StatusTooManyRequests {
		return nil, errRateLimited
	}
	var r struct {
		Config struct {
			Peers []struct {
				PublicKey string `json:"public_key"`
			} `json:"peers"`
			Interface struct {
				Addresses struct{ V4, V6 string } `json:"addresses"`
			} `json:"interface"`
		} `json:"config"`
	}
	if err := json.Unmarshal(raw, &r); err != nil || len(r.Config.Peers) == 0 {
		return nil, fmt.Errorf("HTTP %d: %.200s", resp.StatusCode, raw)
	}
	return &account{
		PrivateKey: base64.StdEncoding.EncodeToString(priv), PeerKey: r.Config.Peers[0].PublicKey,
		V4: r.Config.Interface.Addresses.V4, V6: r.Config.Interface.Addresses.V6,
	}, nil
}

// tunnelDNS builds the WARP bootstrap resolver list. In uBlockDNS mode this list is used only to discover the encrypted resolver endpoints; user destination lookups never fall back to it.
func tunnelDNS(raw string) []netip.Addr {
	seen := map[netip.Addr]bool{}
	var out []netip.Addr
	for _, item := range strings.FieldsFunc(raw, func(r rune) bool {
		return r == ',' || r == ';' || r == ' ' || r == '\n' || r == '\t'
	}) {
		value := strings.TrimSpace(item)
		ip, err := netip.ParseAddr(value)
		if err != nil {
			log("WARP DNS profile rejected resolver " + value + ": invalid IP address")
			continue
		}
		ip = ip.Unmap()
		if ip.Is4In6() || !isPublicDestinationIP(ip) {
			log("WARP DNS profile rejected resolver " + value + ": resolver must be a public unicast IP")
			continue
		}
		if !seen[ip] {
			seen[ip] = true
			out = append(out, ip)
		}
	}
	// Keep public resolvers as last-resort entries so an unreachable custom DNS
	// server does not leave the tunnel without a resolver at all.
	for _, fallback := range []string{"1.1.1.1"} {
		ip := netip.MustParseAddr(fallback)
		if !seen[ip] {
			seen[ip] = true
			out = append(out, ip)
		}
	}
	return out
}

// tunnel is one WireGuard device aimed at one endpoint.
type tunnel struct {
	dev  *device.Device
	tnet *netstack.Net
	ep   string
}

// start brings up a WireGuard device towards one endpoint; nil when it could not be set up.
func start(addrs, dns []netip.Addr, priv, peer []byte, ep string) *tunnel {
	tun, tnet, err := netstack.CreateNetTUN(addrs, dns, 1280)
	if err != nil {
		log("tun " + ep + ": " + err.Error())
		return nil
	}
	dev := device.NewDevice(tun, androidBind{conn.NewStdNetBind().(*conn.StdNetBind)}, device.NewLogger(device.LogLevelSilent, ""))
	cfg := fmt.Sprintf("private_key=%s\nreplace_peers=true\npublic_key=%s\nendpoint=%s\nallowed_ip=0.0.0.0/0\nallowed_ip=::/0\npersistent_keepalive_interval=25\n",
		hex.EncodeToString(priv), hex.EncodeToString(peer), ep)
	if err := dev.IpcSet(cfg); err != nil {
		log("config " + ep + ": " + err.Error())
		dev.Close()
		return nil
	}
	if err := dev.Up(); err != nil {
		log("up " + ep + ": " + err.Error())
	}
	return &tunnel{dev, tnet, ep}
}

// Waits for traffic through an endpoint: the one that worked last time gets a short look alone, the rest are tried all at once.
const knownWait, fanWait = 3 * time.Second, 6 * time.Second

// up starts WireGuard and keeps the first endpoint that carries traffic. The one that worked last time goes first, alone (a
// reachable one answers within a second or two); if it does not, every endpoint is tried at the same time, each in its own
// tunnel, so nine silent ones cost one wait (6 s) and not nine in a row (54 s).
func up(a *account) (*netstack.Net, string, error) {
	addrs := []netip.Addr{netip.MustParseAddr(a.V4)}
	if v6, err := netip.ParseAddr(a.V6); err == nil {
		addrs = append(addrs, v6)
	}
	dns := tunnelDNS(os.Getenv("WARP_TUN_DNS"))
	priv, _ := base64.StdEncoding.DecodeString(a.PrivateKey)
	peer, _ := base64.StdEncoding.DecodeString(a.PeerKey)
	if a.Endpoint != "" {
		if t := start(addrs, dns, priv, peer, a.Endpoint); t != nil {
			if err := works(t.tnet, knownWait); err == nil {
				return t.tnet, t.ep, nil
			} else {
				log("check " + t.ep + ": " + err.Error())
			}
			t.dev.Close()
		}
	}
	var mu sync.Mutex
	var all []*tunnel
	done := false
	candidates := endpointFallbacks(a.Endpoint)
	ch := make(chan *tunnel, len(candidates))
	for _, ep := range candidates {
		go func(ep string) {
			t := start(addrs, dns, priv, peer, ep)
			if t == nil {
				ch <- nil
				return
			}
			mu.Lock()
			if done { // another one won while this one was starting
				mu.Unlock()
				t.dev.Close()
				ch <- nil
				return
			}
			all = append(all, t)
			mu.Unlock()
			if err := works(t.tnet, fanWait); err != nil {
				log("check " + ep + ": " + err.Error())
				ch <- nil
				return
			}
			ch <- t
		}(ep)
	}
	for range candidates {
		if t := <-ch; t != nil {
			mu.Lock()
			done = true
			for _, o := range all { // the others stop now: a server follows the last handshake it saw
				if o != t {
					o.dev.Close()
				}
			}
			mu.Unlock()
			return t.tnet, t.ep, nil
		}
	}
	return nil, "", errors.New("no WARP endpoint reachable")
}

func works(tnet *netstack.Net, wait time.Duration) error {
	c := &http.Client{Timeout: wait, Transport: &http.Transport{DialContext: tnet.DialContext}}
	resp, err := c.Get("https://www.cloudflare.com/cdn-cgi/trace")
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	if !bytes.Contains(b, []byte("warp=on")) {
		return errors.New("not routed through WARP")
	}
	return nil
}

// log lines go to the app's logcat (tag "warp"); only READY/FAIL lines mean anything to it
func log(msg string) {
	fmt.Println("LOG " + msg)
}

const warpTransportErrorHeader = "X-StreamHub-Warp-Error"

type proxy struct {
	tnet *netstack.Net
	rp   *httputil.ReverseProxy
	dns  []netip.Addr // bootstrap resolvers for WARP/uBlockDNS endpoint discovery\n\tuserDNS *userDNS // optional encrypted resolver for user destination lookups
}

// stripWarpTransportMarker removes a header that an untrusted origin could
// otherwise forge to trigger the app's WARP-to-direct fallback.
func stripWarpTransportMarker(response *http.Response) error {
	if response != nil && response.Header != nil {
		response.Header.Del(warpTransportErrorHeader)
	}
	return nil
}

// writeWarpTransportFailure is the only code path that emits the private marker.
func writeWarpTransportFailure(w http.ResponseWriter, target string, err error) {
	// Warp.java forwards helper stdout to Android logcat (tag "warp").
	// HttpURLConnection may hide this proxy-generated 502 body from index diagnostics,
	// so retain the host and underlying transport reason in the helper log as well.
	log("destination " + target + " transport failed: " + short(err))
	w.Header().Set(warpTransportErrorHeader, "transport")
	http.Error(w, "WARP proxy transport failure for "+target+": "+short(err), http.StatusBadGateway)
}

// dialPublic resolves inside the WARP tunnel, rejects the entire answer set if
// any address is non-public, then dials the chosen numeric IP. The HTTP
// transport still owns the original URL hostname for TLS SNI/certificate checks;
// CONNECT clients retain their own TLS hostname because only the TCP target is pinned.
func (p *proxy) dialPublic(ctx context.Context, network, address string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(address)
	if err != nil {
		return nil, err
	}
	log("destination " + host + ":" + port + " via WARP")
	if literal, parseErr := netip.ParseAddr(strings.Trim(host, "[]")); parseErr == nil {
		conn, dialErr := dialValidatedPublicAddresses(ctx, network, port, []netip.Addr{literal}, p.tnet.DialContext)
		if dialErr != nil {
			return nil, fmt.Errorf("destination host %q: %w", host, dialErr)
		}
		return conn, nil
	}
	var ips []netip.Addr
	var err error
	if p.userDNS != nil {
		ips, err = p.userDNS.lookup(ctx, host)
	} else {
		ips, err = lookupWithDNSServers(ctx, host, p.dns, 8*time.Second, 2*time.Second,
			func(dnsCtx context.Context, name string, server netip.Addr) ([]netip.Addr, error) {
				resolver := &net.Resolver{PreferGo: true, Dial: func(dialCtx context.Context, dnsNetwork, _ string) (net.Conn, error) {
					return p.tnet.DialContext(dialCtx, dnsNetwork, net.JoinHostPort(server.String(), "53"))
				}}
				started := time.Now()
				answers, lookupErr := resolver.LookupNetIP(dnsCtx, "ip", name)
				elapsed := time.Since(started).Milliseconds()
				if lookupErr != nil {
					log(fmt.Sprintf("destination bootstrap DNS %s for %s failed (%d ms): %s", server, name, elapsed, short(lookupErr)))
				} else {
					values := make([]string, 0, len(answers))
					for _, answer := range answers { values = append(values, answer.String()) }
					log(fmt.Sprintf("destination DNS %s for %s: %s (%d ms)", server, name, strings.Join(values, " "), elapsed))
				}
				return answers, lookupErr
			})
	}
	if err != nil {
		log("destination " + host + " DNS failed: " + short(err))
		return nil, fmt.Errorf("DNS lookup for destination host %q failed: %w", host, err)
	}
	// Check the complete answer set before trying any address. This avoids
	// accepting a mixed public/private DNS response and pins each attempted
	// socket to one of the already-validated numeric addresses.
	conn, dialErr := dialValidatedPublicAddresses(ctx, network, port, ips, p.tnet.DialContext)
	if dialErr != nil {
		log("destination " + host + " dial failed: " + short(dialErr))
		return nil, fmt.Errorf("destination host %q: %w", host, dialErr)
	}
	return conn, nil
}

// lookupWithDNSServers deliberately uses the resolver IPs configured for the
// WARP netstack. It must not inherit Android/Go's host resolv.conf (which may
// point at a resolver that has no route inside the tunnel).
func lookupWithDNSServers(ctx context.Context, host string, servers []netip.Addr,
	totalTimeout, perServerTimeout time.Duration,
	lookup func(context.Context, string, netip.Addr) ([]netip.Addr, error)) ([]netip.Addr, error) {
	if len(servers) == 0 {
		return nil, fmt.Errorf("DNS lookup for %q failed: no WARP DNS resolvers configured", host)
	}
	if totalTimeout <= 0 || perServerTimeout <= 0 {
		return nil, errors.New("invalid WARP DNS timeout policy")
	}
	lookupCtx, cancel := context.WithTimeout(ctx, totalTimeout)
	defer cancel()
	var failures []string
	for _, server := range servers {
		if err := lookupCtx.Err(); err != nil {
			break
		}
		attemptCtx, attemptCancel := context.WithTimeout(lookupCtx, perServerTimeout)
		answers, err := lookup(attemptCtx, host, server)
		attemptCancel()
		if err == nil && len(answers) > 0 {
			return answers, nil
		}
		if err == nil {
			err = errors.New("resolver returned no addresses")
		}
		failures = append(failures, server.String()+": "+short(err))
	}
	if len(failures) == 0 && lookupCtx.Err() != nil {
		failures = append(failures, lookupCtx.Err().Error())
	}
	return nil, fmt.Errorf("DNS lookup for %q failed via WARP resolvers: %s", host, strings.Join(failures, "; "))
}

// dialValidatedPublicAddresses validates all DNS answers before racing
// candidates with a stagger. One stalled CDN edge cannot serialize the request.
func dialValidatedPublicAddresses(ctx context.Context, network, port string, ips []netip.Addr,
	dial func(context.Context, string, string) (net.Conn, error)) (net.Conn, error) {
	return dialValidatedPublicAddressesWithPolicy(ctx, network, port, ips, dial,
		8*time.Second, 6*time.Second, 250*time.Millisecond)
}

type publicDialResult struct {
	ip netip.Addr
	conn net.Conn
	err error
}

func closeLatePublicDialResults(results <-chan publicDialResult, count int) {
	if count <= 0 {
		return
	}
	go func() {
		for i := 0; i < count; i++ {
			result := <-results
			if result.conn != nil {
				result.conn.Close()
			}
		}
	}()
}

func dialValidatedPublicAddressesWithPolicy(ctx context.Context, network, port string, ips []netip.Addr,
	dial func(context.Context, string, string) (net.Conn, error),
	totalTimeout, attemptTimeout, staggerDelay time.Duration) (net.Conn, error) {
	if err := validatePublicAnswers(ips); err != nil {
		return nil, err
	}
	if totalTimeout <= 0 || attemptTimeout <= 0 || staggerDelay < 0 {
		return nil, errors.New("invalid public dial timeout policy")
	}
	if len(ips) == 0 {
		return nil, errors.New("destination host has no public DNS addresses")
	}

	raceCtx, cancel := context.WithTimeout(ctx, totalTimeout)
	defer cancel()
	results := make(chan publicDialResult, len(ips))
	active := make(map[string]bool)
	failures := make([]string, 0, len(ips))
	launched, finished, next := 0, 0, 0

	launch := func(ip netip.Addr) {
		launched++
		active[ip.String()] = true
		go func() {
			attemptCtx, attemptCancel := context.WithTimeout(raceCtx, attemptTimeout)
			conn, err := dial(attemptCtx, network, net.JoinHostPort(ip.String(), port))
			attemptCancel()
			if err == nil && conn == nil {
				err = errors.New("dial returned a nil connection")
			}
			results <- publicDialResult{ip: ip, conn: conn, err: err}
		}()
	}

	launch(ips[next])
	next++
	timer := time.NewTimer(staggerDelay)
	defer timer.Stop()
	var stagger <-chan time.Time = timer.C

	for {
		if finished == launched && next == len(ips) {
			if len(failures) == 0 {
				return nil, errors.New("no public DNS address could be dialled")
			}
			return nil, fmt.Errorf("all public addresses failed: %s", strings.Join(failures, "; "))
		}
		select {
		case result := <-results:
			finished++
			delete(active, result.ip.String())
			if result.err == nil && result.conn != nil {
				log("destination candidate " + result.ip.String() + " connected")
				cancel()
				closeLatePublicDialResults(results, launched-finished)
				return result.conn, nil
			}
			log("destination candidate " + result.ip.String() + " failed: " + short(result.err))
			failures = append(failures, result.ip.String()+": "+short(result.err))
			if next < len(ips) {
				// An immediate refusal advances early; otherwise the timer staggers the next dial.
				launch(ips[next])
				next++
				if !timer.Stop() {
					select {
					case <-timer.C:
					default:
					}
				}
				timer.Reset(staggerDelay)
				stagger = timer.C
			}
		case <-stagger:
			if next < len(ips) {
				launch(ips[next])
				next++
				timer.Reset(staggerDelay)
				stagger = timer.C
			} else {
				stagger = nil
			}
		case <-raceCtx.Done():
			cancel()
			pending := make([]string, 0, len(active))
			for _, ip := range ips {
				if active[ip.String()] {
					pending = append(pending, ip.String())
				}
			}
			closeLatePublicDialResults(results, launched-finished)
			reason := "total timeout " + totalTimeout.String()
			if ctx.Err() != nil {
				reason = "parent context ended: " + ctx.Err().Error()
			}
			detail := "public address attempts exceeded " + reason
			if len(failures) > 0 {
				detail += "; failed: " + strings.Join(failures, "; ")
			}
			if len(pending) > 0 {
				detail += "; cancelled pending: " + strings.Join(pending, ", ")
			}
			return nil, errors.New(detail)
		}
	}
}

func (p *proxy) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodConnect {
		p.rp.ServeHTTP(w, r)
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	remote, err := p.dialPublic(ctx, "tcp", r.Host)
	cancel()
	if err != nil {
		writeWarpTransportFailure(w, r.Host, err)
		return
	}
	client, buf, err := w.(http.Hijacker).Hijack()
	if err != nil {
		remote.Close()
		return
	}
	client.Write([]byte("HTTP/1.1 200 Connection established\r\n\r\n"))
	go func() { io.Copy(remote, buf); remote.Close(); client.Close() }()
	io.Copy(client, remote)
	remote.Close()
	client.Close()
}

// androidBind hides the concrete *conn.StdNetBind type so wireguard-go skips its netlink
// route listener, which Android's sandbox refuses ("permission denied") for app processes.
type androidBind struct{ *conn.StdNetBind }
