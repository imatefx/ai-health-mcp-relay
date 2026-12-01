package com.imatefx.healthmcp

import java.net.URI

/**
 * Public pages the app links to: privacy policy, terms, account deletion and support. They live on the website
 * of the hosted relay, so they are built from the origin (scheme, host and port) of [siteUrl], normally
 * [BuildConfig.DEFAULT_RELAY_URL]. Only `https://` sites are accepted.
 */
class AppLinks(siteUrl: String) {
    private val origin: String = run {
        val uri = URI(siteUrl.trim())
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty()) {
            "Site URL must be https with a host: $siteUrl"
        }
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        "https://${uri.host.lowercase()}$port"
    }

    val privacyPolicy: String = "$origin/privacy"
    val terms: String = "$origin/terms"
    val deleteAccount: String = "$origin/delete-account"
    val support: String = "$origin/support"

    companion object {
        const val SUPPORT_EMAIL = "support@imatefx.com"
        const val SUPPORT_MAILTO = "mailto:$SUPPORT_EMAIL"

        /** Source code and the licenses of the app and its dependencies. */
        const val SOURCE_CODE = "https://github.com/imatefx/ai-health-mcp-relay"

        /** Links for the hosted relay this build ships with. */
        val Default: AppLinks by lazy { AppLinks(BuildConfig.DEFAULT_RELAY_URL) }
    }
}
