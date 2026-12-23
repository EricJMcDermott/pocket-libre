package org.pocketlibre.core

import org.pocketlibre.core.protocol.LinkEvent
import org.pocketlibre.core.protocol.LinkEvents
import org.pocketlibre.core.protocol.Pocket
import org.pocketlibre.core.protocol.PocketLink

/** Behaves like the recorder in PROTOCOL.md, quirks included. */
class FakeRecorder(
    files: Map<Pair<String, String>, Pair<Int, ByteArray>> = emptyMap(),
    var boundKey: String? = null,
    val firmware: String = "1.8.9",
    val wifiFirmware: String = "V9",
    override val maxPayload: Int = 244,
    capacity: Int = 1_000_000,
) : PocketLink {
    private val queue = LinkEvents(capacity) { connected = false }
    override val events get() = queue.incoming
    @Volatile override var connected = true
    val commands = mutableListOf<String>()
    val files = files.toMutableMap()

    /** Names it says it deleted but keeps. */
    var keeps = emptySet<String>()

    /** Never answers anything: a connection that went silent. */
    var silent = false

    /** Answers an emptied date with nothing instead of a count of zero. */
    var mutesEmptyDates = false
    var audioOn = false

    /** Firmware 1.8.9 sends the short last packet of each block twice, and counts both in the size it announces. */
    var duplicateTails = false
    var dropAudioAfter = Int.MAX_VALUE
    var disconnectAfter = Int.MAX_VALUE
    var omitListEnd = 0
    var omitDirsSum = false
    var joinNotifications = false
    var onWifi: (String) -> Unit = {}
    var pendingFile: ByteArray? = null

    fun reply(text: String) { queue.offer(LinkEvent.Reply("MCU&$text".toByteArray())) }

    override suspend fun write(payload: ByteArray) {
        val c = String(payload).removePrefix("APP&").also(commands::add)
        if (silent && !c.startsWith("SK&")) return
        when {
            c.startsWith("SK&") -> {
                val key = c.removePrefix("SK&")
                if (boundKey == null) boundKey = key
                if (key == boundKey) {
                    if (joinNotifications) queue.offer(LinkEvent.Reply("MCU&SK&OK&0MCU&BLE&30".toByteArray())) else reply("SK&OK&0")
                } else reply("SK&ERR")
            }
            c == "BAT" -> reply("BAT&78")
            c == "FW" -> reply("FW&$firmware")
            c == "WF" -> reply("WF&$wifiFirmware")
            c == "SPACE" -> reply("SPA&52000&59000")
            c == "MAC" -> reply("MAC&AABBCCDDEEFF")
            c == "STE" -> reply("STE&0")
            c.startsWith("T&") -> reply("T&OK")
            c == "LIST_DIRS" -> {
                val dates = files.keys.map { it.first }.distinct()
                dates.forEach { reply("DIRS&$it") }
                if (!omitDirsSum) reply("DIRS_SUM&${dates.size}")
            }
            c.startsWith("LIST&") -> {
                val of = files.filterKeys { it.first == c.removePrefix("LIST&") }
                of.forEach { (k, v) -> reply("F&${k.first}&${k.second}&${v.first}") }
                if (omitListEnd > 0) omitListEnd-- else if (of.isEmpty() && mutesEmptyDates) Unit else reply("LIST&${of.size}")
            }
            c.startsWith("D&") -> {
                val (date, name) = c.removePrefix("D&").split("&")
                if (name !in keeps) files.remove(date to name)
                reply("D")
            }
            c == "U&WIFI" || c.startsWith("WIFI") || c == "WPING" -> onWifi(c)
            c.startsWith("U&") -> {
                val (date, name) = c.removePrefix("U&").split("&")
                val data = files.getValue(date to name).second
                reply("U&${data.size + if (duplicateTails) data.size / Pocket.BLE_BLOCK_SIZE * (Pocket.BLE_BLOCK_SIZE % maxPayload) else 0}")
                pendingFile = data
                if (audioOn && onWifiIdle) stream(data)
            }
        }
    }

    var onWifiIdle = true

    private fun stream(data: ByteArray) {
        var sent = 0
        for (block in data.asList().chunked(Pocket.BLE_BLOCK_SIZE)) {
            val packets = block.chunked(maxPayload).map { it.toByteArray() }
            packets.forEachIndexed { i, p ->
                if (sent >= disconnectAfter) {
                    connected = false
                    queue.offer(LinkEvent.Disconnected("gone"))
                    return
                }
                if (sent < dropAudioAfter) queue.offer(LinkEvent.Audio(p))
                sent += p.size
                if (duplicateTails && i == packets.lastIndex && p.size < maxPayload && block.size == Pocket.BLE_BLOCK_SIZE) {
                    queue.offer(LinkEvent.Audio(p))
                }
            }
        }
        if (dropAudioAfter == Int.MAX_VALUE) reply("OFF")
    }

    override suspend fun subscribeAudio() { audioOn = true }
    override suspend fun unsubscribeAudio() { audioOn = false }
    override suspend fun close() { connected = false; queue.close() }
}
