package com.moying.app

import android.net.Uri

private val CmsPageParameters = setOf("ac", "pg", "wd", "t", "ids")

/** Build an AppleCMS request from a zero-based catalog page. */
internal fun cmsRequestUrl(
    address: String,
    action: String,
    page: Int = Catalog.FirstPage,
    query: String = "",
    type: String? = null,
    filters: Map<String, String> = emptyMap(),
    omitTimeWindow: Boolean = false,
): String {
    val api = Uri.parse(address)
    val builder = api.buildUpon().clearQuery().fragment(null)
    for (name in api.queryParameterNames) {
        if (name in CmsPageParameters || name in filters || (omitTimeWindow && name == "h")) continue
        api.getQueryParameters(name).forEach { builder.appendQueryParameter(name, it) }
    }

    builder.appendQueryParameter("ac", action).appendQueryParameter("pg", (page + 1).toString())
    if (query.isNotEmpty()) builder.appendQueryParameter("wd", query)
    if (type != null) builder.appendQueryParameter("t", type)
    filters.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
    return builder.build().toString()
}
