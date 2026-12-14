// SPDX-License-Identifier: GPL-3.0-only
package route

import (
	"testing"

	"github.com/metacubex/chi"
	"github.com/metacubex/mihomo/adapter/provider"
)

func TestMoyingRoutes(t *testing.T) {
	r := router(true, "local-test", "/dns-query", Cors{})
	for _, c := range []struct {
		method, path string
		want         bool
	}{
		{"GET", "/version", true},
		{"GET", "/configs", true},
		{"GET", "/proxies", true},
		{"GET", "/proxies/main", true},
		{"PUT", "/proxies/main", true},
		{"GET", "/proxies/node/delay", true},
		{"GET", "/group/auto/delay", true},
		{"GET", "/providers/proxies", true},
		{"GET", "/providers/proxies/sub_0/node/healthcheck", true},
		{"PUT", "/configs", false},
		{"PATCH", "/configs", false},
		{"POST", "/upgrade", false},
		{"POST", "/restart", false},
		{"GET", "/debug/pprof/", false},
		{"GET", "/logs", false},
		{"GET", "/dns-query", false},
	} {
		if r.Match(chi.NewRouteContext(), c.method, c.path) != c.want {
			t.Errorf("unexpected route availability: %s %s", c.method, c.path)
		}
	}
	if router(false, "", "", Cors{}).Match(chi.NewRouteContext(), "GET", "/version") {
		t.Fatal("controller exposed without a secret")
	}
}

func TestMoyingProvider(t *testing.T) {
	skipped := []map[string]any{
		{"type": "easytier", "name": "a"},
		{"type": "zerotier", "name": "b"},
		{"type": "tailscale", "name": "c"},
		{"type": "wireguard", "name": "d", "ip-stack": map[string]any{"mode": "gvisor"}},
		{"type": "openvpn", "name": "e", "ip_stack": map[string]any{"Mode": "gVisor"}},
	}
	cfg := map[string]any{"type": "inline", "payload": skipped}
	if _, err := provider.ParseProxyProvider("empty", cfg, nil); err == nil {
		t.Fatal("all unsupported nodes must fail validation")
	}
	cfg["payload"] = append(skipped, map[string]any{
		"type": "http", "name": "local", "server": "127.0.0.1", "port": 12345,
	})
	p, err := provider.ParseProxyProvider("mixed", cfg, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer p.(*provider.InlineProvider).Close()
	if nodes := p.Proxies(); len(nodes) != 1 || nodes[0].Name() != "local" {
		t.Fatalf("expected just the local proxy, got %v", nodes)
	}
}
