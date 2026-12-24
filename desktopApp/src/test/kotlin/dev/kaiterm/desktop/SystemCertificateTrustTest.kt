package dev.kaiterm.desktop

import java.net.Socket
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SystemCertificateTrustTest {
    @Test
    fun preservesEngineContextForEachTrustManager() {
        val calls = mutableListOf<String>()
        val manager = CompositeTrustManager(listOf(testManager(calls, false), testManager(calls, true)))
        val engine = SSLContext.getDefault().createSSLEngine("example.com", 443)

        manager.checkServerTrusted(emptyArray(), "RSA", engine)

        assertEquals(listOf("engine:example.com", "engine:example.com"), calls)
    }

    @Test
    fun rejectsCertificatesWhenEveryTrustManagerRejectsThem() {
        val manager = CompositeTrustManager(listOf(testManager(mutableListOf(), false)))
        val engine = SSLContext.getDefault().createSSLEngine("example.com", 443)

        assertFailsWith<CertificateException> { manager.checkServerTrusted(emptyArray(), "RSA", engine) }
    }

    private fun testManager(calls: MutableList<String>, accept: Boolean) = object : X509ExtendedTrustManager() {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = error("Missing connection context")
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) = error("Unexpected socket")
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) {
            calls += "engine:${engine.peerHost}"
            if (!accept) throw CertificateException("Not trusted")
        }
    }
}
