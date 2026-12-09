package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RemoteHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Turns a tokenized dsh URL (`http://127.0.0.1:<port>/?token=…`) into an authenticated endpoint.
 *
 * The flow is dsh's own browser flow, so no dsh plugin is needed on the Host: `GET /` with the
 * token answers `303` and `Set-Cookie: dsh-auth-<hash>=…`, and the cookie — bound to the request's
 * `Host` authority, which is the tunnel's own `127.0.0.1:<localPort>` — authorizes every `/api`
 * call. The cookie is a capability: memory only, never written to disk, never logged.
 */
object RemoteAuth {
    /**
     * The Host's URL (from its log) plus [tunnel] become an authenticated endpoint. Throws
     * [RemoteHostException] when the Host refuses the token or mints no cookie.
     */
    suspend fun endpoint(host: RemoteHost, tunnel: SshTunnel, tokenUrl: String): RemoteEndpoint = withContext(Dispatchers.IO) {
        val parsed = runCatching { URI.create(tokenUrl.trim()) }.getOrNull()
            ?: throw RemoteHostException("the remote harness printed an unreadable URL")
        val authority = parsed.authority ?: throw RemoteHostException("the remote URL has no host:port")
        val baseUrl = "http://" + authority
        val cookie = mint(parsed)
        RemoteEndpoint(host, tunnel, baseUrl, cookie)
    }

    private fun mint(url: URI): String {
        val authority = url.authority ?: throw RemoteHostException("the remote URL has no host:port")
        // dsh's browser auth mints a cookie whose name is bound to the request's Host authority
        // (`dsh-auth-<base64url(sha256(host))>`) and redirects to `./`; follow it with redirects off.
        val connection = (url.toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        try {
            val status = connection.responseCode
            if (status !in 300..399 && status !in 200..299) {
                throw RemoteHostException("the remote harness refused the connection (HTTP " + status + ")")
            }
            // Android exposes repeated Set-Cookie headers both folded and as a list, depending on the
            // release: accept the first dsh-auth cookie from either shape.
            val values = connection.headerFields.entries
                .filter { (name, _) -> name != null && name.equals("Set-Cookie", ignoreCase = true) }
                .flatMap { (_, list) -> list }
            val joined = listOfNotNull(connection.getHeaderField("Set-Cookie")) + values
            val cookie = joined.firstNotNullOfOrNull { value ->
                value.substringBefore(';').trim().takeIf { it.startsWith("dsh-auth-") }
            } ?: throw RemoteHostException("the remote harness did not authenticate the phone")
            if (cookie.substringBefore('=') != cookieName(authority)) {
                throw RemoteHostException("the remote harness minted a cookie for another authority")
            }
            return cookie
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /**
     * The cookie name dsh's `client-connection` mints for one authority: `dsh-auth-` + base64url of
     * the authority's SHA-256 (verified against the shipped `dsh-client-connection`).
     */
    internal fun cookieName(authority: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(authority.toByteArray())
        return "dsh-auth-" + android.util.Base64.encodeToString(
            digest, android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING or android.util.Base64.URL_SAFE,
        )
    }



    /** Whether [cookie] is one the Host still accepts (a cheap authenticated GET). */
    suspend fun verify(endpoint: RemoteEndpoint): Boolean = withContext(Dispatchers.IO) {
        val url = URL(endpoint.baseUrl)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("Cookie", endpoint.cookie)
        }
        try {
            connection.responseCode in 200..399
        } catch (_: Exception) {
            false
        } finally {
            runCatching { connection.disconnect() }
        }
    }
}
