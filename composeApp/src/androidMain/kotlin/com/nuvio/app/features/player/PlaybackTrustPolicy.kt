package com.nuvio.app.features.player

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * Decides which hosts may skip TLS validation during playback. Public hosts are always
 * validated by the system; self-signed certificates are only accepted for local network
 * addresses, or for every host when the user turned on "Allow untrusted HTTPS certificates".
 */
internal object PlaybackTrustPolicy {

    private val localSuffixes = listOf(".local", ".lan", ".home.arpa")
    private val ipv4Literal = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    // Read from storage on purpose: this runs on OkHttp threads, and the repository's lazy load
    // is not safe to start from there. SharedPreferences reads are thread-safe and always current.
    private fun allowAnyHost(): Boolean = runCatching {
        PlayerSettingsStorage.loadAllowUntrustedHttpsCertificates() == true
    }.getOrDefault(false)

    fun mayBeUntrusted(host: String?, allowAll: Boolean = allowAnyHost()): Boolean {
        if (allowAll) return true
        return isLocalNetworkHost(host)
    }

    /** For handing a source to a player that validates TLS itself: true when any of [urls] may skip it. */
    fun mayBeUntrustedUrl(vararg urls: String?, allowAll: Boolean = allowAnyHost()): Boolean =
        urls.any { url ->
            url?.toHttpUrlOrNull()?.let { mayBeUntrusted(it.host, allowAll) } == true
        }

    fun isLocalNetworkHost(rawHost: String?): Boolean {
        val host = rawHost?.trim()?.trim('[', ']')?.lowercase(Locale.ROOT)?.trimEnd('.')
        if (host.isNullOrEmpty()) return false
        if (host == "localhost") return true
        if (localSuffixes.any { host.endsWith(it) }) return true
        val isLiteral = ipv4Literal.matches(host) || host.contains(':')
        if (!isLiteral) return false
        val bytes = runCatching { InetAddress.getByName(host.substringBefore('%')).address }
            .getOrNull() ?: return false
        return if (bytes.size == 4) {
            val a = bytes[0].toInt() and 0xFF
            val b = bytes[1].toInt() and 0xFF
            a == 10 ||
                a == 127 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254)
        } else {
            val first = bytes[0].toInt() and 0xFF
            val second = bytes[1].toInt() and 0xFF
            val isLoopback = bytes.take(15).all { it.toInt() == 0 } && bytes[15].toInt() == 1
            isLoopback ||
                (first and 0xFE) == 0xFC ||
                (first == 0xFE && (second and 0xC0) == 0x80)
        }
    }

    private val systemTrustManager: X509TrustManager by lazy {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    val hostnameVerifier: HostnameVerifier = HostnameVerifier { host, session ->
        mayBeUntrusted(host) || HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)
    }

    /** System validation, relaxed per host by [mayBeUntrusted]. */
    val trustManager: X509TrustManager = object : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            systemTrustManager.checkClientTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
            checkClientTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
            checkClientTrusted(chain, authType)

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            validate(null) { systemTrustManager.checkServerTrusted(chain, authType) }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
            validate(peerHost(socket)) {
                val delegate = systemTrustManager
                if (delegate is X509ExtendedTrustManager) {
                    delegate.checkServerTrusted(chain, authType, socket)
                } else {
                    delegate.checkServerTrusted(chain, authType)
                }
            }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
            validate(engine?.peerHost) {
                val delegate = systemTrustManager
                if (delegate is X509ExtendedTrustManager) {
                    delegate.checkServerTrusted(chain, authType, engine)
                } else {
                    delegate.checkServerTrusted(chain, authType)
                }
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = systemTrustManager.acceptedIssuers

        private inline fun validate(host: String?, check: () -> Unit) {
            try {
                check()
            } catch (error: CertificateException) {
                if (!mayBeUntrusted(host)) throw error
            }
        }

        private fun peerHost(socket: Socket?): String? {
            val sslSocket = socket as? SSLSocket
            return sslSocket?.handshakeSession?.peerHost ?: socket?.inetAddress?.hostAddress
        }
    }
}
