package org.pocketlibre.android.protocol

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProtocolTest {
    @Test
    fun splitMessages_handlesBackToBack() {
        assertThat(splitMessages("MCU&WIFIOMCU&OFF"))
            .containsExactly("MCU&WIFIO", "MCU&OFF")
            .inOrder()
    }

    @Test
    fun splitMessages_stripsNuls() {
        assertThat(splitMessages("MCU&SK&OK\u0000")).containsExactly("MCU&SK&OK")
    }

    @Test
    fun parseListing_complete() {
        val responses = listOf(
            "MCU&F&2026-03-28&20260328001919&6222",
            "MCU&F&2026-03-28&20260328010000&10",
            "MCU&LIST&2",
        )
        val (recs, complete) = MessageParser.parseListing(responses)
        assertThat(complete).isTrue()
        assertThat(recs).hasSize(2)
        assertThat(recs[0].durationS).isEqualTo(6222)
        assertThat(recs[0].estimatedBytes).isEqualTo(6222 * 4000)
    }

    @Test
    fun parseListing_incompleteWithoutCount() {
        val responses = listOf("MCU&F&2026-03-28&20260328001919&10")
        val (_, complete) = MessageParser.parseListing(responses)
        assertThat(complete).isFalse()
    }

    @Test
    fun parseListing_skipsUnsafeNamesButCountsThem() {
        val responses = listOf(
            "MCU&F&2026-03-28&../evil&10",
            "MCU&F&2026-03-28&20260328001919&10",
            "MCU&LIST&2",
        )
        val (recs, complete) = MessageParser.parseListing(responses)
        assertThat(complete).isTrue()
        assertThat(recs).hasSize(1)
    }

    @Test
    fun authResult() {
        assertThat(MessageParser.authResult(listOf("MCU&SK&OK"))).isTrue()
        assertThat(MessageParser.authResult(listOf("MCU&SK&ERR"))).isFalse()
        assertThat(MessageParser.authResult(listOf("MCU&BAT&50"))).isNull()
    }

    @Test
    fun sessionKeyValidation() {
        assertThat(isValidSessionKey("ABCDEFGH12345678")).isTrue()
        assertThat(isValidSessionKey("short")).isFalse()
        assertThat(generateSessionKey()).hasLength(16)
    }

    @Test
    fun parseStorage() {
        val (used, total) = MessageParser.parseStorage(listOf("MCU&SPA&060846&061032"))
        assertThat(total).isEqualTo(61032)
        assertThat(used).isEqualTo(61032 - 60846)
    }

    @Test
    fun phSortKey() {
        val a = DeviceRecording("2026-10-09", "PH261009032636", 8)
        assertThat(a.sortKey.second).startsWith("20")
    }
}
