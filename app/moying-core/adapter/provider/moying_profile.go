// SPDX-License-Identifier: GPL-3.0-only
// Moying, 2026-12-14. Skip only features omitted at compile time.
package provider

import (
	"strings"

	"github.com/metacubex/mihomo/constant/features"
)

// An unavailable adapter would otherwise fail the entire subscription.
// Leave malformed nodes and empty provider handling to the upstream parser.
func moyingUnsupported(node map[string]any) bool {
	kind, _ := node["type"].(string)
	switch strings.ToLower(kind) {
	case "easytier":
		return features.NoEasyTier
	case "zerotier":
		return features.NoZeroTier
	case "tailscale":
		return features.NoTailscale || !features.WithGVisor
	case "wireguard", "openvpn", "masque":
		stack, _ := moyingOption(node, "ip-stack").(map[string]any)
		mode, _ := moyingOption(stack, "mode").(string)
		return !features.WithGVisor && strings.EqualFold(mode, "gvisor")
	}
	return false
}

// Match the upstream decoder's case and underscore aliases (ip-stack / ip_stack).
func moyingOption(node map[string]any, key string) any {
	if value, ok := node[key]; ok {
		return value
	}
	for name, value := range node {
		if strings.EqualFold(strings.ReplaceAll(name, "_", "-"), key) {
			return value
		}
	}
	return nil
}
