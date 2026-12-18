package main

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"strings"
	"testing"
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
	attempts := 0
	peer, remote := net.Pipe()
	defer remote.Close()
	got, err := dialValidatedPublicAddresses(context.Background(), "tcp", "443", ips,
		func(ctx context.Context, network, address string) (net.Conn, error) {
			attempts++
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
	if attempts != 2 {
		t.Fatalf("attempted %d addresses, want 2", attempts)
	}
	got.Close()
}

func TestDialValidatedPublicAddressesRejectsMixedPrivateSetBeforeDial(t *testing.T) {
	ips := []netip.Addr{
		netip.MustParseAddr("1.1.1.1"),
		netip.MustParseAddr("192.168.1.10"),
	}
	attempts := 0
	_, err := dialValidatedPublicAddresses(context.Background(), "tcp", "443", ips,
		func(ctx context.Context, network, address string) (net.Conn, error) {
			attempts++
			return nil, errors.New("must not be called")
		})
	if err == nil {
		t.Fatal("mixed public/private answer set was accepted")
	}
	if attempts != 0 {
		t.Fatalf("dialled %d addresses before rejecting unsafe DNS answers", attempts)
	}
}

func TestDialValidatedPublicAddressesReportsAllFailures(t *testing.T) {
	ips := []netip.Addr{netip.MustParseAddr("1.1.1.1"), netip.MustParseAddr("8.8.8.8")}
	attempts := 0
	_, err := dialValidatedPublicAddresses(context.Background(), "tcp", "443", ips,
		func(ctx context.Context, network, address string) (net.Conn, error) {
			attempts++
			return nil, errors.New("no route")
		})
	if err == nil {
		t.Fatal("expected all address attempts to fail")
	}
	if attempts != len(ips) {
		t.Fatalf("attempted %d addresses, want %d", attempts, len(ips))
	}
	if !strings.Contains(err.Error(), "all public addresses failed") {
		t.Fatalf("unexpected error: %v", err)
	}
}

