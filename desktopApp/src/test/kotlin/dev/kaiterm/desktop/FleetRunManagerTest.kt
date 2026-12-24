package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.cleanActionOutput
import kotlin.test.Test
import kotlin.test.assertEquals

class FleetRunManagerTest {
    @Test
    fun resultOutputHidesCommandEchoesAndStatusProbesButPreservesColors() {
        val output = "test$ echo ready\r\n\u001B[32mready\u001B[0m\r\n\u001B]1337;KaiTermStatus=test:0\u0007test$ \r\n"
        assertEquals("\u001B[32mready\u001B[0m", cleanActionOutput(output, listOf("echo ready")))
    }
}
