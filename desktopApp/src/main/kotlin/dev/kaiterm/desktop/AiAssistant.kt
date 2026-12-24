package dev.kaiterm.desktop

import dev.kaiterm.shared.ai.AiChatSession
import dev.kaiterm.shared.ai.HttpAiTransport
import dev.kaiterm.shared.ai.fetchAiModels
import dev.kaiterm.shared.ai.parseOllamaModelList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** The same chat session Android uses, over the shared HTTP transport. */
internal fun newAiChatSession(configuration: JsonObject, apiKey: String, connection: JsonObject, discoveryOutput: String, discoveryOk: Boolean) =
    AiChatSession(configuration, apiKey, connection, discoveryOutput, discoveryOk, HttpAiTransport(), { UUID.randomUUID().toString() })

/** The models a provider offers; Ollama's come from the local `ollama list`, the others from their APIs. */
internal suspend fun fetchProviderModels(provider: String, apiKey: String, accountId: String = ""): List<String> =
    if (provider == "ollama") fetchOllamaModels() else fetchAiModels(provider, apiKey, accountId)

private suspend fun fetchOllamaModels(): List<String> = withContext(Dispatchers.IO) {
    val process = try {
        ProcessBuilder("ollama", "list").start()
    } catch (error: IOException) {
        throw IllegalStateException("Could not run ollama list: ${error.message}", error)
    }
    // Read both streams off this thread: reading them here would only return once the process exits, so the timeout could never fire.
    val stdout = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readText() } }
    val stderr = CompletableFuture.supplyAsync { process.errorStream.bufferedReader().use { it.readText() } }
    if (!process.waitFor(15, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        throw IllegalStateException("ollama list timed out.")
    }
    if (process.exitValue() != 0) throw IllegalStateException(stderr.get().trim().ifBlank { "Could not run ollama list." })
    parseOllamaModelList(stdout.get())
}
