package dev.kaiterm.desktop

import kotlinx.serialization.json.JsonObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** One shared HTTP client for the account server and the AI providers. */
internal object Http {
    class Response(val status: Int, val body: String) {
        val ok: Boolean get() = status in 200..299
    }

    // Built on first use so it picks up the default SSLContext that enableSystemCertificateAuthorities() installs at startup.
    private val client: HttpClient by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build()
    }

    fun get(url: String, headers: Map<String, String>, timeoutMs: Int): Response =
        send(request(url, headers, timeoutMs).GET().build())

    /**
     * Posts [body] as JSON. [track] receives the in-flight call (and null when it ends) so a caller can cancel it;
     * a cancelled call throws [java.util.concurrent.CancellationException].
     * The response is returned whatever its status; network failures throw (timeouts as [java.net.http.HttpTimeoutException]).
     */
    fun postJson(url: String, headers: Map<String, String>, body: JsonObject, timeoutMs: Int, track: (CompletableFuture<*>?) -> Unit = {}): Response =
        send(
            request(url, headers, timeoutMs).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
            track
        )

    private fun request(url: String, headers: Map<String, String>, timeoutMs: Int): HttpRequest.Builder =
        HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(timeoutMs.toLong())).header("Accept", "application/json")
            .also { builder -> headers.forEach { (name, value) -> builder.header(name, value) } }

    private fun send(request: HttpRequest, track: (CompletableFuture<*>?) -> Unit = {}): Response {
        val call = client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        track(call)
        try {
            val response = call.get()
            return Response(response.statusCode(), response.body().orEmpty())
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } finally {
            track(null)
        }
    }
}
