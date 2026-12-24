package org.pocketlibre.todotest.core

/** A model file at a fixed revision, so that the size and checksum stay true. */
data class ModelSpec(
    val id: String,
    val name: String,
    val maker: String,
    val note: String,
    val license: String,
    val licenseUrl: String,
    val repository: String,
    val revision: String,
    val file: String,
    val bytes: Long,
    val sha256: String,
) {
    val url get() = "https://huggingface.co/$repository/resolve/$revision/$file"
}

object Models {
    val all = listOf(
        ModelSpec(
            id = "gemma-4-e2b", name = "Gemma 4 E2B", maker = "Google", note = "The largest of the three",
            license = "Apache 2.0", licenseUrl = "https://www.apache.org/licenses/LICENSE-2.0",
            repository = "litert-community/gemma-4-E2B-it-litert-lm", revision = "c6a1202a829ddd234650c1adaebfa7215c935c8b",
            file = "gemma-4-E2B-it.litertlm", bytes = 2_481_831_936,
            sha256 = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
        ),
        ModelSpec(
            id = "lfm3-1.7b", name = "LFM3-1.7B", maker = "Liquid AI", note = "The middle one",
            license = "LFM Open License 1.0", licenseUrl = "https://huggingface.co/litert-community/LFM3-1.7B-LiteRT/blob/d85db748f94732e738473b61ac07f9b4830037e2/LICENSE",
            repository = "litert-community/LFM3-1.7B-LiteRT", revision = "d85db748f94732e738473b61ac07f9b4830037e2",
            file = "LFM3-1.7B_mixed_int4_ekv4096.litertlm", bytes = 1_441_693_696,
            sha256 = "662dd1c3d844081ccfaaac8ee26daf477788f08aedbc7588d52465296064de64",
        ),
        ModelSpec(
            id = "qwen3.5-0.8b", name = "Qwen3.5-0.8B", maker = "Alibaba", note = "The smallest and fastest",
            license = "Apache 2.0", licenseUrl = "https://www.apache.org/licenses/LICENSE-2.0",
            repository = "litert-community/Qwen3.5-0.8B", revision = "9a09945f7292db1696aa49342cc0d2fe010363a1",
            file = "Qwen3.5-0.8B_mixed48_h1024.litertlm", bytes = 486_539_264,
            sha256 = "61c65dbcaa86461184df1b60a82941c5d3e65fb535411d1b2192ccf222e98b35",
        ),
    )

    fun of(id: String) = all.first { it.id == id }
}
