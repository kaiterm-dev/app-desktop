package dev.kaiterm.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.InetSocketAddress
import java.net.http.HttpTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HttpTest {
    private fun withServer(block: (base: String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/echo") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            val reply = """{"method":"${exchange.requestMethod}","auth":"${exchange.requestHeaders.getFirst("Authorization")}","type":"${exchange.requestHeaders.getFirst("Content-Type")}","body":${body.ifBlank { "null" }}}"""
            exchange.sendResponseHeaders(200, reply.length.toLong()); exchange.responseBody.use { it.write(reply.toByteArray()) }
        }
        server.createContext("/bad") { exchange ->
            val reply = """{"error":"nope"}"""
            exchange.sendResponseHeaders(400, reply.length.toLong()); exchange.responseBody.use { it.write(reply.toByteArray()) }
        }
        server.createContext("/slow") { exchange -> Thread.sleep(3000); exchange.sendResponseHeaders(200, -1); exchange.close() }
        server.start()
        try { block("http://127.0.0.1:${server.address.port}") } finally { server.stop(0) }
    }

    @Test
    fun postsJsonWithHeadersAndGets() = withServer { base ->
        val post = Http.postJson("$base/echo", mapOf("Authorization" to "Bearer t"), buildJsonObject { put("a", 1) }, 5000)
        assertTrue(post.ok)
        assertEquals("""{"method":"POST","auth":"Bearer t","type":"application/json","body":{"a":1}}""", post.body)
        val get = Http.get("$base/echo", emptyMap(), 5000)
        assertTrue(get.body.startsWith("""{"method":"GET","auth":"null""""), get.body)
    }

    @Test
    fun anErrorStatusStillReturnsItsBody() = withServer { base ->
        val response = Http.get("$base/bad", emptyMap(), 5000)
        assertEquals(400, response.status)
        assertEquals("""{"error":"nope"}""", response.body)
        assertTrue(!response.ok)
    }

    @Test
    fun aSlowServerTimesOut() = withServer { base ->
        assertFailsWith<HttpTimeoutException> { Http.get("$base/slow", emptyMap(), 300) }
    }

    @Test
    fun aTrackedCallCanBeCancelled() = withServer { base ->
        val call = AtomicReference<CompletableFuture<*>?>(null)
        Thread { while (call.get() == null) Thread.sleep(10); Thread.sleep(100); call.get()!!.cancel(true) }.start()
        assertFailsWith<CancellationException> {
            Http.postJson("$base/slow", emptyMap(), buildJsonObject { put("a", 1) }, 10_000) { if (it != null) call.set(it) }
        }
    }
}
