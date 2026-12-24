package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.HiddenCommandEcho
import kotlin.test.Test
import kotlin.test.assertEquals

class HiddenCommandEchoTest {
    @Test
    fun statusWrappedCommandKeepsItsOutputAndHidesTheMarker() {
        val filter = HiddenCommandEcho()
        val marker = "\u001B]1337;KaiTermStatus=test:"
        val wrapper = "date; __kaiterm_rc=\$?; printf '\\033]1337;KaiTermStatus=test:%s\\007' \"\$__kaiterm_rc\""
        filter.begin(wrapper, marker, replacement = "date")
        assertEquals("host$ date\r\nWed Oct 28 20:00:00 UTC 2026\r\n", filter.filter("host$ $wrapper\r\nWed Oct 28 20:00:00 UTC 2026\r\n${marker}0".encodeToByteArray()).decodeToString())
        assertEquals("host$ ", filter.filter("\u0007host$ ".encodeToByteArray()).decodeToString())
        assertEquals("next output\n", filter.filter("next output\n".encodeToByteArray()).decodeToString())
    }

    @Test
    fun textCommandOutputIsShownWhileItRunsAndOnlyTheMarkerIsHeldBack() {
        val filter = HiddenCommandEcho()
        val marker = "\u001B]1337;KaiTermStatus=test:"
        filter.begin("sleep 9; __kaiterm_rc=\$?", marker, replacement = "sleep 9")
        assertEquals("host$ sleep 9\r\n", filter.filter("host$ sleep 9; __kaiterm_rc=\$?\r\n".encodeToByteArray()).decodeToString())
        assertEquals("tick\r\n", filter.filter("tick\r\n\u001B]13".encodeToByteArray()).decodeToString())
        assertEquals("host$ ", filter.filter("37;KaiTermStatus=test:0\u0007host$ ".encodeToByteArray()).decodeToString())
    }

    @Test
    fun statusProbeWithoutAnEchoHidesItsStatusAndKeepsFollowingOutput() {
        val filter = HiddenCommandEcho()
        val marker = "\u001B]1337;KaiTermStatus=test:"
        filter.begin(" printf probe", marker)
        val response = "${marker}0\u0007\u001B[32mready\u001B[0m"
        assertEquals("\u001B[32mready\u001B[0m", filter.filter(response.encodeToByteArray()).decodeToString())
    }

    @Test
    fun statusProbeRedrawsTheExistingPromptInsteadOfAddingAnotherLine() {
        val filter = HiddenCommandEcho()
        val marker = "\u001B]1337;KaiTermStatus=test:"
        filter.begin("hidden probe", marker)
        assertEquals("\r\u001B[2Khost$ ", filter.filter("hidden probe\r\n\r\u001B[2K${marker}0\u0007host$ ".encodeToByteArray()).decodeToString())
    }

    @Test
    fun suppressedSystemPromptDiscardsItsWholeWrapper() {
        val filter = HiddenCommandEcho()
        val marker = "\u001B]1337;KaiTermStatus=test:"
        filter.begin("internal setup", marker, discardUntilMarker = true)
        assertEquals("host$ ", filter.filter("internal setup\r\n${marker}0\u0007host$ ".encodeToByteArray()).decodeToString())
    }

    @Test
    fun suppressedCommandErasesThePromptLineItRanFromBeforeItsOwnPrompt() {
        val filter = HiddenCommandEcho()
        val marker = "\u001B]1337;KaiTermStatus=test:"
        filter.begin("internal setup", marker, discardUntilMarker = true, eraseLine = true)
        assertEquals("\r\u001B[2Khost$ ", filter.filter("internal setup\r\n${marker}0\u0007host$ ".encodeToByteArray()).decodeToString())
    }

    @Test
    fun actionBeforeASuppressedCommandHidesOnlyItsIntermediatePrompt() {
        val filter = HiddenCommandEcho()
        val marker = "\u001B]1337;KaiTermStatus=test:"
        val wrapper = "date; __kaiterm_rc=\$?; printf '\\033]1337;KaiTermStatus=test:%s\\007' \"\$__kaiterm_rc\""
        filter.begin(wrapper, marker, replacement = "date", discardPromptAfterMarker = true)
        assertEquals("date\r\nWed Oct 28 22:15:24 GMT 2026\r\n", filter.filter("$wrapper\r\nWed Oct 28 22:15:24 GMT 2026\r\n${marker}0\u0007host$ ".encodeToByteArray()).decodeToString())
    }

    @Test
    fun wrappedCommandEchoKeepsOnlyTheVisibleCommand() {
        val filter = HiddenCommandEcho()
        val wrapped = "echo done; printf marker"
        filter.begin(wrapped, replacement = "echo done")
        assertEquals("host$ echo done\r\ndone\r\n", filter.filter("host$ echo done; pr \r<one; printf marker\r\ndone\r\n".encodeToByteArray()).decodeToString())
    }

    @Test
    fun wrappedAiCommandEchoShowsOnlyTheProposedCommand() {
        val filter = HiddenCommandEcho()
        val capture = dev.kaiterm.shared.ai.AiCommandCapture("uptime", id = "test")
        filter.begin(capture.line, replacement = "uptime")
        val shown = StringBuilder()
        shown.append(filter.filter(("host$ " + capture.line.trimStart() + "\r\n").encodeToByteArray()).decodeToString())
        shown.append(filter.filter("up 3 days\r\n".encodeToByteArray()).decodeToString())
        assertEquals("host$ uptime\r\nup 3 days\r\n", shown.toString())
    }

    @Test
    fun hiddenInputWithoutAnEchoReleasesACompletedStatusMarker() {
        val filter = HiddenCommandEcho()
        val marker = "\u001B]1337;KaiTermStatus=test:"
        filter.begin("secret")
        assertEquals("${marker}1\u0007host$ ", filter.filter("${marker}1\u0007host$ ".encodeToByteArray()).decodeToString())
    }
}
