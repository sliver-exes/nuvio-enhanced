package com.nuvio.app.features.downloads

import java.util.concurrent.ConcurrentHashMap
import okhttp3.Interceptor
import okhttp3.Response

/**
 * fork:hosts:cookies — a host that hands out a session cookie on the first response expects it on the Range requests
 * that follow. Remembers each host's cookies for the process and adds the ones a request does not carry itself, on every
 * hop (redirects included); cookies the link came with always win. Name and value only: no path, domain or expiry rules.
 */
internal class SessionCookieInterceptor : Interceptor {
    private val byHost = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host
        val saved = byHost[host]
        val built = if (saved.isNullOrEmpty()) request else {
            val own = request.header("Cookie").orEmpty()
            val ownNames = own.split(';').map { it.substringBefore('=').trim() }.toSet()
            val extra = saved.filterKeys { it !in ownNames }.map { "${it.key}=${it.value}" }
            if (extra.isEmpty()) request
            else request.newBuilder().header("Cookie", (listOf(own).filter { it.isNotBlank() } + extra).joinToString("; ")).build()
        }
        val response = chain.proceed(built)
        val headers = response.headers("Set-Cookie")
        if (headers.isNotEmpty() && (byHost.size < MAX_HOSTS || byHost.containsKey(host))) {
            val jar = byHost.getOrPut(host) { ConcurrentHashMap() }
            headers.forEach { raw ->
                val pair = raw.substringBefore(';')
                val name = pair.substringBefore('=', "").trim()
                val value = pair.substringAfter('=', "").trim()
                if (name.isEmpty()) return@forEach
                val gone = value.isEmpty() || raw.contains("max-age=0", ignoreCase = true)
                if (gone) jar.remove(name) else jar[name] = value
            }
        }
        return response
    }

    private companion object {
        const val MAX_HOSTS = 64
    }
}
