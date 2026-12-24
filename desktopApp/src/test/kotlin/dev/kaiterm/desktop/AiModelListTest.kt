package dev.kaiterm.desktop

import dev.kaiterm.shared.ai.parseOllamaModelList
import kotlin.test.Test
import kotlin.test.assertEquals

class AiModelListTest {
    @Test
    fun parsesOllamaListOutputSkippingHeaderAndAnsiCodes() {
        val stdout = "NAME\tID\tSIZE\tMODIFIED\n" +
            "[1mllama3:latest[0m\tabc123\t4.7 GB\t2 days ago\n" +
            "mistral:7b\tdef456\t4.1 GB\t3 weeks ago\n"
        assertEquals(listOf("llama3:latest", "mistral:7b"), parseOllamaModelList(stdout))
    }

    @Test
    fun parsesOllamaListOutputWithoutHeaderRow() {
        assertEquals(listOf("phi3"), parseOllamaModelList("phi3\tabc\t2.2 GB\n"))
    }

    @Test
    fun emptyOllamaOutputYieldsNoModels() {
        assertEquals(emptyList(), parseOllamaModelList(""))
        assertEquals(emptyList(), parseOllamaModelList("NAME\tID\tSIZE\tMODIFIED\n"))
    }

    @Test
    fun dedupesAndSortsCaseInsensitively() {
        assertEquals(listOf("alpha", "Beta"), parseOllamaModelList("Beta\tx\nalpha\tx\nBeta\tx\n"))
    }
}
