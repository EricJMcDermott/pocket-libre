package org.pocketlibre.android.audio

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.pocketlibre.android.protocol.ProtocolConstants

class Mp3RepairTest {
    @Test
    fun validate_pocketFrameHeader() {
        // Build a few MPEG-2 Layer III 32kbps 16kHz frames (144 bytes each without padding)
        val header = ProtocolConstants.MP3_FRAME_HEADER
        val frame = header + ByteArray(140) { 0 }
        assertThat(frame.size).isEqualTo(144)
        val data = frame + frame + frame
        val v = Mp3Repair.validate(data)
        assertThat(v.ok).isTrue()
        assertThat(v.frames).isEqualTo(3)
    }

    @Test
    fun validate_rejectsEmpty() {
        val v = Mp3Repair.validate(byteArrayOf(1, 2, 3, 4))
        assertThat(v.ok).isFalse()
    }
}
