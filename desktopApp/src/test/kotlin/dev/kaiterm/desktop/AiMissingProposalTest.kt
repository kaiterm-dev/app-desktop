package dev.kaiterm.desktop

import dev.kaiterm.shared.ai.AiChatSession
import dev.kaiterm.shared.ai.AiTransport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class AiMissingProposalTest {
    private class ScriptedTransport(private val replies: List<JsonObject>) : AiTransport {
        var calls = 0
        override suspend fun postJson(url: String, headers: Map<String, String>, body: JsonObject, timeoutMs: Int, providerName: String) = replies[calls++]
        override fun cancel() = Unit
    }

    private fun gemini(vararg parts: JsonObject) = buildJsonObject {
        put("candidates", buildJsonArray {
            add(buildJsonObject { putJsonObject("content") { put("role", "model"); put("parts", buildJsonArray { parts.forEach(::add) }) } })
        })
    }

    private fun text(value: String) = buildJsonObject { put("text", value) }
    private fun call(command: String) = buildJsonObject {
        putJsonObject("functionCall") {
            put("name", "propose_command")
            putJsonObject("args") { put("command", command); put("explanation", "list services"); put("risk", "read_only") }
        }
    }

    private fun session(transport: AiTransport) = AiChatSession(
        buildJsonObject { put("provider", "gemini"); put("model", "gemini-flash-lite-latest") }, "key", buildJsonObject { put("name", "core8") },
        "", true, transport, { "id" }
    )

    @Test
    fun asksAgainWhenTheModelOnlyTalksAboutApproval() = runBlocking {
        val transport = ScriptedTransport(listOf(gemini(text("Please approve the command to list services.")), gemini(call("systemctl list-units"))))
        val result = session(transport).chat("how is node-exporter configured?")
        assertEquals(2, transport.calls)
        assertEquals(listOf("systemctl list-units"), result.commands.map { it.command })
    }

    @Test
    fun plainAnswersAreNotRetried() = runBlocking {
        val transport = ScriptedTransport(listOf(gemini(text("It listens on port 9100."))))
        val result = session(transport).chat("which port?")
        assertEquals(1, transport.calls)
        assertEquals("It listens on port 9100.", result.text)
    }
}
