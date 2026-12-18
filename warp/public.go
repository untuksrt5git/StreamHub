package main

import (
	"errors"
	"fmt"
	"net/netip"
)

// isPublicDestinationIP accepts globally routable unicast addresses only.
// Keep this conservative: a single special-use answer makes the entire DNS
// result unsafe, even if another answer in the set is public.
func isPublicDestinationIP(ip netip.Addr) bool {
	if !ip.IsValid() || ip.Zone() != "" || ip.Is4In6() || !ip.IsGlobalUnicast() || ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() {
		return false
	}
	prefixes := []string{
		"0.0.0.0/8", "100.64.0.0/10", "192.0.0.0/24", "192.0.2.0/24",
		"192.31.196.0/24", "192.52.193.0/24", "192.88.99.0/24",
		"192.175.48.0/24", "198.18.0.0/15", "198.51.100.0/24",
		"203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4",
		"2001::/23", "2001:db8::/32", "2002::/16", "3fff::/20",
		"5f00::/16", "2620:4f:8000::/48",
	}
	for _, raw := range prefixes {
		p := netip.MustParsePrefix(raw)
		if p.Contains(ip) {
			return false
		}
	}
	return true
}

func validatePublicAnswers(ips []netip.Addr) error {
	if len(ips) == 0 {
		return errors.New("destination host has no DNS addresses")
	}
	for _, ip := range ips {
		if !isPublicDestinationIP(ip) {
			return fmt.Errorf("destination resolves to non-public or special-use address %s", ip)
		}
	}
	return nil
}
