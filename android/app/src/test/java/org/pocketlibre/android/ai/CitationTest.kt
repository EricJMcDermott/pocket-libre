package org.pocketlibre.android.ai

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CitationTest {
    @Test
    fun extractsOnlyValidIds() {
        val text = "We agreed [seg-1] and maybe [seg-999] plus [seg-2]."
        val valid = setOf("seg-1", "seg-2")
        assertThat(AnthropicClient.extractCitations(text, valid))
            .containsExactly("seg-1", "seg-2")
            .inOrder()
    }
}
