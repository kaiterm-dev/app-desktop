package dev.kaiterm.desktop

import dev.kaiterm.shared.ai.AiChatSession
import dev.kaiterm.shared.ai.AiTransport
import dev.kaiterm.shared.ai.aiModelsRequest
import dev.kaiterm.shared.ai.aiResponseError
import dev.kaiterm.shared.ai.parseAiModels
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class AiChatCompletionsTest {
    private class RecordingTransport(private val replies: List<JsonObject>) : AiTransport {
        val urls = mutableListOf<String>()
        val bodies = mutableListOf<JsonObject>()
        override suspend fun postJson(url: String, headers: Map<String, String>, body: JsonObject, timeoutMs: Int, providerName: String): JsonObject {
            urls += url
            bodies += body
            return replies[bodies.size - 1]
        }
        override fun cancel() = Unit
    }

    private fun reply(content: String, vararg calls: JsonObject) = buildJsonObject {
        put("choices", buildJsonArray {
            add(buildJsonObject {
                putJsonObject("message") {
                    put("role", "assistant")
                    put("content", content)
                    if (calls.isNotEmpty()) put("tool_calls", buildJsonArray { calls.forEach(::add) })
                }
            })
        })
    }

    private fun call(id: String, command: String) = buildJsonObject {
        put("id", id)
        put("type", "function")
        putJsonObject("function") {
            put("name", "propose_command")
            put("arguments", buildJsonObject { put("command", command); put("explanation", "check"); put("risk", "read_only") }.toString())
        }
    }

    private fun session(provider: String, transport: AiTransport) = AiChatSession(
        buildJsonObject { put("provider", provider); put("model", "nvidia/nvidia-nemotron-nano-9b-v2"); put("account_id", "abc123") }, "key", buildJsonObject { put("name", "core8") },
        "", true, transport, { "id" }
    )

    @Test
    fun proposesOnlyTheFirstCommandAndReturnsItsResult() = runBlocking {
        val transport = RecordingTransport(listOf(reply("", call("call_1", "uptime"), call("call_2", "df -h")), reply("Up for 3 days.")))
        val chat = session("nvidia", transport)
        val proposal = chat.chat("how long has it been up?").commands.single()
        assertEquals("uptime", proposal.command)
        assertEquals("Up for 3 days.", chat.submitCommandResult(proposal, "up 3 days", ok = true).text)

        assertEquals("https://integrate.api.nvidia.com/v1/chat/completions", transport.urls.first())
        val messages = transport.bodies.last()["messages"] as JsonArray
        val assistant = messages[messages.size - 2].jsonObject
        assertEquals(1, (assistant["tool_calls"] as JsonArray).size)
        val tool = messages.last().jsonObject
        assertEquals("tool", tool["role"]?.jsonPrimitive?.content)
        assertEquals("call_1", tool["tool_call_id"]?.jsonPrimitive?.content)
    }

    @Test
    fun cloudflareUsesTheAccountsEndpointAndListsItsModels() = runBlocking {
        val transport = RecordingTransport(listOf(reply("It listens on port 9100.")))
        session("cloudflare", transport).chat("which port?")
        assertEquals("https://api.cloudflare.com/client/v4/accounts/abc123/ai/v1/chat/completions", transport.urls.single())

        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/abc123/ai/models/search?task=Text%20Generation&per_page=100",
            aiModelsRequest("cloudflare", "key", "abc123").url
        )
        val models = buildJsonObject {
            put("result", buildJsonArray {
                add(buildJsonObject { put("name", "@cf/qwen/qwen2.5-coder-32b-instruct") })
                add(buildJsonObject { put("name", "@cf/meta/llama-3.3-70b-instruct-fp8-fast") })
            })
        }
        assertEquals(listOf("@cf/meta/llama-3.3-70b-instruct-fp8-fast", "@cf/qwen/qwen2.5-coder-32b-instruct"), parseAiModels("cloudflare", models))
        assertEquals("Authentication error", aiResponseError("""{"success":false,"errors":[{"code":10000,"message":"Authentication error"}]}""", "failed"))
    }

    @Test
    fun aToolCallWrittenAsJsonTextBecomesAProposal() = runBlocking {
        val json = """{"command":"systemctl status opensips","explanation":"Checks whether the OpenSIPS service is active.","risk":"read_only"}"""
        val transport = RecordingTransport(listOf(reply(json), reply("OpenSIPS is running.")))
        val chat = session("cloudflare", transport)
        val result = chat.chat("is opensips running?")
        assertEquals("", result.text)
        val proposal = result.commands.single()
        assertEquals("systemctl status opensips", proposal.command)
        assertEquals("read_only", proposal.risk)
        assertEquals("OpenSIPS is running.", chat.submitCommandResult(proposal, "active (running)", ok = true).text)
        val tool = (transport.bodies.last()["messages"] as JsonArray).last().jsonObject
        assertEquals(proposal.callId, tool["tool_call_id"]?.jsonPrimitive?.content)
    }

    @Test
    fun groqUsesItsOwnEndpoint() = runBlocking {
        val transport = RecordingTransport(listOf(reply("It listens on port 9100.")))
        assertEquals("It listens on port 9100.", session("groq", transport).chat("which port?").text)
        assertEquals("https://api.groq.com/openai/v1/chat/completions", transport.urls.single())
    }
}
