package io.github.androidbuildautomation

import java.net.URL
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.security.cert.X509Certificate


object PaxSigningClient {

    private val paxSslSocketFactory by lazy {
        val trustManager = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> {
                return emptyArray()
            }

            override fun checkClientTrusted(
                chain: Array<X509Certificate>,
                authType: String
            ) {
            }

            override fun checkServerTrusted(
                chain: Array<X509Certificate>,
                authType: String
            ) {
                // Temporary: bypass server certificate validation.
            }
        }

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(
            null,
            arrayOf<TrustManager>(trustManager),
            SecureRandom()
        )

        sslContext.socketFactory
    }

    fun openConnection(url: String): HttpsURLConnection {
        val connection = URL(url).openConnection() as HttpsURLConnection

        connection.sslSocketFactory = paxSslSocketFactory

        connection.hostnameVerifier =
            HttpsURLConnection.getDefaultHostnameVerifier()

        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        connection.useCaches = false

        return connection
    }
}
