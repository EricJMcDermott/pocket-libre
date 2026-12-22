package org.pocketlibre.android.audio

object Mp3Native {
    init {
        try {
            System.loadLibrary("pocketlibre_native")
        } catch (_: Throwable) {
            // Unit tests run without the .so
        }
    }

    external fun nativeValidate(data: ByteArray): String
    external fun nativeRemoveDuplicates(data: ByteArray): ByteArray
}
