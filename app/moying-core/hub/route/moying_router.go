// SPDX-License-Identifier: GPL-3.0-only
// Moying, 2026-12-14. Only expose the calls used by ProxyAccelerator.
package route

import "github.com/metacubex/chi"

func router(_ bool, secret, _ string, _ Cors) *chi.Mux {
	r := chi.NewRouter()
	if secret == "" {
		return r
	}
	r.Use(authentication(secret))
	r.Get("/version", version)
	r.Get("/configs", getConfigs)
	r.Get("/proxies", getProxies)
	r.Get("/providers/proxies", getProviders)

	node := r.With(parseProxyName, findProxyByName)
	node.Get("/proxies/{name}", getProxy)
	node.Put("/proxies/{name}", updateProxy)
	node.Get("/proxies/{name}/delay", getProxyDelay)
	node.Get("/group/{name}/delay", getGroupDelay)
	r.With(parseProviderName, findProviderByName, parseProxyName, findProviderProxyByName).
		Get("/providers/proxies/{providerName}/{name}/healthcheck", getProxyDelay)
	return r
}
