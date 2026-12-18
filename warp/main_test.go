package main

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestTunnelDNSUsesConfiguredResolversAndFallbacks(t *testing.T) {
	got := tunnelDNS("9.9.9.9, 2001:4860:4860::8888,9.9.9.9")
	want := []netip.Addr{
		netip.MustParseAddr("9.9.9.9"),
		netip.MustParseAddr("2001:4860:4860::8888"),
		netip.MustParseAddr("1.1.1.1"),
		netip.MustParseAddr("1.0.0.1"),
	}
	if len(got) != len(want) {
		t.Fatalf("got %v, want %v", got, want)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("got %v, want %v", got, want)
		}
	}
}

func TestTunnelDNSRejectsPrivateAndSpecialUseResolvers(t *testing.T) {
	for _, raw := range []string{
		"127.0.0.1", "10.0.0.1", "192.168.1.1", "169.254.1.1",
		"100.64.0.1", "0.0.0.0", "224.0.0.1", "240.0.0.1",
		"::1", "fc00::1", "fe80::1", "2001:db8::1", "ff02::1",
	} {
		got := tunnelDNS(raw)
		if len(got) != 2 || got[0].String() != "1.1.1.1" || got[1].String() != "1.0.0.1" {
			t.Errorf("tunnelDNS(%q) accepted non-public resolver: %v", raw, got)
		}
	}
}

func TestTunnelDNSKeepsOnlyPublicResolversAndFallbacks(t *testing.T) {
	got := tunnelDNS("9.9.9.9,192.168.1.1,2001:4860:4860::8888,fc00::1")
	want := []netip.Addr{
		netip.MustParseAddr("9.9.9.9"),
		netip.MustParseAddr("2001:4860:4860::8888"),
		netip.MustParseAddr("1.1.1.1"),
		netip.MustParseAddr("1.0.0.1"),
	}
	if len(got) != len(want) {
		t.Fatalf("got %v, want %v", got, want)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("resolver %d = %v, want %v", i, got[i], want[i])
		}
	}
}

func TestTunnelDNSFallsBackForEmptyOrInvalidInput(t *testing.T) {
	for _, raw := range []string{"", "not-an-ip,999.999.999.999"} {
		got := tunnelDNS(raw)
		if len(got) != 2 || got[0].String() != "1.1.1.1" || got[1].String() != "1.0.0.1" {
			t.Fatalf("tunnelDNS(%q) = %v", raw, got)
		}
	}
}

func TestEndpointFallbacksPrioritizeLastGoodWithoutRepeatingIt(t *testing.T) {
	got := endpointFallbacks(endpoints[2])
	if len(got) != len(endpoints)-1 {
		t.Fatalf("got %d fallback endpoints, want %d", len(got), len(endpoints)-1)
	}
	for _, ep := range got {
		if ep == endpoints[2] {
			t.Fatalf("last-good endpoint %q was retried in the parallel fallback set", ep)
		}
	}
	if got[0] != endpoints[0] || got[1] != endpoints[1] {
		t.Fatalf("fallback order changed: %v", got)
	}
}

func TestEndpointFallbacksWithoutLastGoodKeepsAllCandidates(t *testing.T) {
	got := endpointFallbacks("")
	if len(got) != len(endpoints) {
		t.Fatalf("got %d endpoints, want %d", len(got), len(endpoints))
	}
	for i := range endpoints {
		if got[i] != endpoints[i] {
			t.Fatalf("candidate %d = %q, want %q", i, got[i], endpoints[i])
		}
	}
}

func TestPublicDestinationIPPolicy(t *testing.T) {
	cases := []struct {
		ip string
		ok bool
	}{
		{"8.8.8.8", true},
		{"1.1.1.1", true},
		{"2001:4860:4860::8888", true},
		{"127.1.0.1", false},
		{"10.0.0.1", false},
		{"100.64.0.1", false},
		{"169.254.1.1", false},
		{"192.0.2.1", false},
		{"192.31.196.1", false},
		{"198.19.0.1", false},
		{"203.0.113.1", false},
		{"240.0.0.1", false},
		{"::1", false},
		{"fc00::1", false},
		{"2001:db8::1", false},
		{"2002::1", false},
		{"3fff::1", false},
		{"5f00::1", false},
		{"2620:4f:8000::1", false},
		{"::ffff:127.0.0.1", false},
	}
	for _, tc := range cases {
		t.Run(tc.ip, func(t *testing.T) {
			got := isPublicDestinationIP(netip.MustParseAddr(tc.ip))
			if got != tc.ok {
				t.Fatalf("isPublicDestinationIP(%s) = %v, want %v", tc.ip, got, tc.ok)
			}
		})
	}
}

func TestPublicAnswersRejectMixedPublicAndPrivateDNS(t *testing.T) {
	answers := []netip.Addr{netip.MustParseAddr("8.8.8.8"), netip.MustParseAddr("192.168.1.1")}
	if err := validatePublicAnswers(answers); err == nil {
		t.Fatal("mixed public/private DNS answer set was accepted")
	}
}

func TestPublicAnswersRejectEmptySet(t *testing.T) {
	if err := validatePublicAnswers(nil); err == nil {
		t.Fatal("empty DNS answer set was accepted")
	}
}

func TestDialValidatedPublicAddressesTriesNextAddress(t *testing.T) {
	ips := []netip.Addr{
		netip.MustParseAddr("2606:4700:4700::1111"),
		netip.MustParseAddr("1.1.1.1"),
	}
var attempts atomic.Int32
	peer, remote := net.Pipe()
	defer remote.Close()
	got, err := dialValidatedPublicAddresses(context.Background(), "tcp", "443", ips,
		func(ctx context.Context, network, address string) (net.Conn, error) {
			attempts.Add(1)
			if strings.HasPrefix(address, "[2606:") {
				return nil, errors.New("IPv6 route unavailable")
			}
			if address != "1.1.1.1:443" {
				t.Fatalf("unexpected dial address %q", address)
			}
			return peer, nil
		})
	if err != nil {
		t.Fatalf("second public address should succeed: %v", err)
	}
	if attempts.Load() != 2 {
		t.Fatalf("attempted %d addresses, want 2", attempts.Load())
	}
	got.Close()
}

func TestDialValidatedPublicAddressesRejectsMixedPrivateSetBeforeDial(t *testing.T) {
	ips := []netip.Addr{
		netip.MustParseAddr("1.1.1.1"),
		netip.MustParseAddr("192.168.1.10"),
	}
var attempts atomic.Int32
	_, err := dialValidatedPublicAddresses(context.Background(), "tcp", "443", ips,
		func(ctx context.Context, network, address string) (net.Conn, error) {
			attempts.Add(1)
			return nil, errors.New("must not be called")
		})
	if err == nil {
		t.Fatal("mixed public/private answer set was accepted")
	}
	if attempts.Load() != 0 {
		t.Fatalf("dialled %d addresses before rejecting unsafe DNS answers", attempts.Load())
	}
}

func TestDialValidatedPublicAddressesReportsAllFailures(t *testing.T) {
	ips := []netip.Addr{netip.MustParseAddr("1.1.1.1"), netip.MustParseAddr("8.8.8.8")}
var attempts atomic.Int32
	_, err := dialValidatedPublicAddresses(context.Background(), "tcp", "443", ips,
		func(ctx context.Context, network, address string) (net.Conn, error) {
			attempts.Add(1)
			return nil, errors.New("no route")
		})
	if err == nil {
		t.Fatal("expected all address attempts to fail")
	}
	if attempts.Load() != int32(len(ips)) {
		t.Fatalf("attempted %d addresses, want %d", attempts.Load(), len(ips))
	}
	if !strings.Contains(err.Error(), "all public addresses failed") {
		t.Fatalf("unexpected error: %v", err)
	}
}


func TestDialValidatedPublicAddressesRacesCandidatesAndCancelsLosers(t *testing.T) {
    ips := []netip.Addr{
        netip.MustParseAddr("2606:4700:4700::1111"),
        netip.MustParseAddr("1.1.1.1"),
        netip.MustParseAddr("8.8.8.8"),
    }
    var attempts atomic.Int32
    firstCancelled := make(chan struct{})
    peer, remote := net.Pipe()
    defer remote.Close()

    got, err := dialValidatedPublicAddressesWithPolicy(context.Background(), "tcp", "443", ips,
        func(ctx context.Context, network, address string) (net.Conn, error) {
            attempts.Add(1)
            switch {
            case strings.HasPrefix(address, "[2606:"):
                <-ctx.Done()
                close(firstCancelled)
                return nil, ctx.Err()
            case address == "1.1.1.1:443":
                return peer, nil
            default:
                return nil, errors.New("third candidate should not start")
            }
        }, 2*time.Second, time.Second, 30*time.Millisecond)
    if err != nil {
        t.Fatalf("second candidate should win the race: %v", err)
    }
    got.Close()
    select {
    case <-firstCancelled:
    case <-time.After(time.Second):
        t.Fatal("losing first candidate was not cancelled")
    }
    if attempts.Load() != 2 {
        t.Fatalf("started %d candidates; want only the first two", attempts.Load())
    }
}

func TestDialValidatedPublicAddressesEnforcesTotalTimeout(t *testing.T) {
    ips := []netip.Addr{
        netip.MustParseAddr("1.1.1.1"),
        netip.MustParseAddr("8.8.8.8"),
        netip.MustParseAddr("9.9.9.9"),
        netip.MustParseAddr("1.0.0.1"),
    }
    started := time.Now()
    _, err := dialValidatedPublicAddressesWithPolicy(context.Background(), "tcp", "443", ips,
        func(ctx context.Context, network, address string) (net.Conn, error) {
            <-ctx.Done()
            return nil, ctx.Err()
        }, 120*time.Millisecond, time.Second, 20*time.Millisecond)
    elapsed := time.Since(started)
    if err == nil || !strings.Contains(err.Error(), "total timeout") {
        t.Fatalf("expected bounded total timeout diagnostic, got %v", err)
    }
    if elapsed > 500*time.Millisecond {
        t.Fatalf("total timeout took %s; expected under 500ms", elapsed)
    }
    if !strings.Contains(err.Error(), "cancelled pending") {
        t.Fatalf("pending candidate diagnostics missing: %v", err)
    }
}

func TestRemoteOriginCannotForgeWarpTransportMarker(t *testing.T) {
    response := &http.Response{Header: make(http.Header)}
    response.Header.Set(warpTransportErrorHeader, "transport")
    if err := stripWarpTransportMarker(response); err != nil {
        t.Fatalf("stripWarpTransportMarker returned error: %v", err)
    }
    if got := response.Header.Get(warpTransportErrorHeader); got != "" {
        t.Fatalf("origin marker survived proxy response handling: %q", got)
    }
}

func TestLocalWarpTransportFailureSetsPrivateMarker(t *testing.T) {
    recorder := httptest.NewRecorder()
    writeWarpTransportFailure(recorder, "origin.example:443", errors.New("no route"))
    if recorder.Code != http.StatusBadGateway {
        t.Fatalf("status = %d, want 502", recorder.Code)
    }
    if got := recorder.Header().Get(warpTransportErrorHeader); got != "transport" {
        t.Fatalf("marker = %q, want transport", got)
    }
    if !strings.Contains(recorder.Body.String(), "origin.example:443") {
        t.Fatalf("failure body did not name target: %q", recorder.Body.String())
    }
}


func TestLookupWithDNSServersFallsBackToConfiguredResolver(t *testing.T) {
    servers := []netip.Addr{
        netip.MustParseAddr("1.1.1.1"),
        netip.MustParseAddr("1.0.0.1"),
    }
    expected := []netip.Addr{netip.MustParseAddr("8.8.8.8")}
    var used []netip.Addr
    got, err := lookupWithDNSServers(context.Background(), "raw.githubusercontent.com", servers,
        time.Second, 100*time.Millisecond,
        func(ctx context.Context, host string, server netip.Addr) ([]netip.Addr, error) {
            used = append(used, server)
            if host != "raw.githubusercontent.com" {
                t.Fatalf("lookup host = %q", host)
            }
            if server == servers[0] {
                return nil, errors.New("no route to host")
            }
            return expected, nil
        })
    if err != nil {
        t.Fatalf("second configured resolver should succeed: %v", err)
    }
    if len(used) != 2 || used[0] != servers[0] || used[1] != servers[1] {
        t.Fatalf("resolver order = %v, want %v", used, servers)
    }
    if len(got) != 1 || got[0] != expected[0] {
        t.Fatalf("answers = %v, want %v", got, expected)
    }
}

func TestLookupWithDNSServersReportsHostAndResolverCauses(t *testing.T) {
    servers := []netip.Addr{
        netip.MustParseAddr("1.1.1.1"),
        netip.MustParseAddr("1.0.0.1"),
    }
    _, err := lookupWithDNSServers(context.Background(), "raw.githubusercontent.com", servers,
        time.Second, 100*time.Millisecond,
        func(ctx context.Context, host string, server netip.Addr) ([]netip.Addr, error) {
            if server == servers[0] {
                return nil, errors.New("no route to host")
            }
            return nil, errors.New("i/o timeout")
        })
    if err == nil {
        t.Fatal("expected DNS resolution to fail")
    }
    message := err.Error()
    for _, want := range []string{"raw.githubusercontent.com", "1.1.1.1", "1.0.0.1", "no route to host", "i/o timeout"} {
        if !strings.Contains(message, want) {
            t.Fatalf("diagnostic %q does not contain %q", message, want)
        }
    }
}

func TestLookupWithDNSServersEnforcesTotalTimeout(t *testing.T) {
    servers := []netip.Addr{
        netip.MustParseAddr("1.1.1.1"),
        netip.MustParseAddr("1.0.0.1"),
        netip.MustParseAddr("8.8.8.8"),
    }
    started := time.Now()
    _, err := lookupWithDNSServers(context.Background(), "slow.example", servers,
        100*time.Millisecond, time.Second,
        func(ctx context.Context, host string, server netip.Addr) ([]netip.Addr, error) {
            <-ctx.Done()
            return nil, ctx.Err()
        })
    elapsed := time.Since(started)
    if err == nil || !strings.Contains(err.Error(), "slow.example") {
        t.Fatalf("expected hostname DNS timeout, got %v", err)
    }
    if elapsed > 500*time.Millisecond {
        t.Fatalf("DNS failover took %s; expected under 500ms", elapsed)
    }
}

func TestLookupWithDNSServersRejectsEmptyResolverList(t *testing.T) {
    _, err := lookupWithDNSServers(context.Background(), "example.com", nil,
        time.Second, time.Second,
        func(context.Context, string, netip.Addr) ([]netip.Addr, error) {
            t.Fatal("lookup called without DNS resolvers")
            return nil, nil
        })
    if err == nil || !strings.Contains(err.Error(), "no WARP DNS resolvers configured") {
        t.Fatalf("unexpected empty resolver error: %v", err)
    }
}
