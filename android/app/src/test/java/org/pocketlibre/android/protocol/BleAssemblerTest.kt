package org.pocketlibre.android.protocol

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BleAssemblerTest {
    @Test
    fun dropsDuplicatedBlockTail_firmware189() {
        val sync = ProtocolConstants.MP3_SYNC_WORD
        val audio = sync + ByteArray(3 * 4096 + 1000 - 2) { (it * 7 % 251).toByte() }
        val withDup = BleAudioAssembler.splitBlocks(audio, duplicate = true)
        val assembler = BleAudioAssembler()
        for (p in withDup) assembler.accept(p)
        assertThat(assembler.duplicateBytes).isGreaterThan(0)
        assertThat(assembler.keptSize).isEqualTo(audio.size)
        assertThat(assembler.receivedSize).isEqualTo(audio.size + assembler.duplicateBytes)
        assertThat(assembler.toByteArray()).isEqualTo(audio)
    }

    @Test
    fun keepsQuietRepeatsThatAreNotBlockTails() {
        val packet = ByteArray(50) { 0x11 }
        val assembler = BleAudioAssembler()
        assembler.accept(packet)
        assembler.accept(packet.copyOf())
        // Not a block-closing short packet after exact 4096 fill, so both kept
        assertThat(assembler.keptSize).isEqualTo(100)
        assertThat(assembler.duplicateBytes).isEqualTo(0)
    }

    @Test
    fun trimToSyncWord() {
        val assembler = BleAudioAssembler()
        assembler.accept(byteArrayOf(0x00, 0x01))
        assembler.accept(ProtocolConstants.MP3_SYNC_WORD + byteArrayOf(0x48, 0xC4.toByte()))
        val trimmed = assembler.trimToSyncWord()
        assertThat(trimmed[0]).isEqualTo(0xFF.toByte())
        assertThat(trimmed[1]).isEqualTo(0xF3.toByte())
    }
}
