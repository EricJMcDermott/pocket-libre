package org.pocketlibre.todotest.engine

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import org.pocketlibre.todotest.core.Answer
import org.pocketlibre.todotest.core.AnswerReader
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.Part
import org.pocketlibre.todotest.core.Prompt

data class Reply(
    val raw: String,
    val answer: Answer,
    val milliseconds: Long,
    val readTokens: Int,
    val writtenTokens: Int,
    val readPerSecond: Double,
    val writtenPerSecond: Double,
)

/** One loaded model. The phone app and the desktop evaluation both go through here. */
@OptIn(ExperimentalApi::class)
class TodoModel private constructor(private val engine: Engine, val loadMilliseconds: Long) : AutoCloseable {
    @Volatile private var open: Conversation? = null

    fun find(part: Part, language: Language): Reply {
        val began = System.nanoTime()
        val setup = ConversationConfig(
            systemInstruction = Contents.of(Prompt.system(language)),
            initialMessages = Prompt.examples(language).flatMap { listOf(Message.user(it.transcript), Message.model(it.answer)) },
            samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1),
            thinkingConfig = ThinkingConfig(enableThinking = false),
            enableResponseFormat = true,
        )
        // A fresh conversation for every part: nothing said in one part may leak into the next.
        return engine.createConversation(setup).use { conversation ->
            open = conversation
            try {
                val message = conversation.sendMessage(
                    Prompt.user(part),
                    maxOutputToken = LONGEST_ANSWER,
                    responseFormat = ResponseFormat.json(Prompt.schema(part)),
                )
                val raw = message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                val took = (System.nanoTime() - began) / 1_000_000
                val speed = conversation.getBenchmarkInfo()
                Reply(
                    raw = raw,
                    answer = AnswerReader.read(raw, part),
                    milliseconds = took,
                    readTokens = speed.lastPrefillTokenCount,
                    writtenTokens = speed.lastDecodeTokenCount,
                    readPerSecond = speed.lastPrefillTokensPerSecond,
                    writtenPerSecond = speed.lastDecodeTokensPerSecond,
                )
            } finally {
                open = null
            }
        }
    }

    fun stop() {
        open?.cancelProcess()
    }

    override fun close() = engine.close()

    companion object {
        private const val CONTEXT = 4_096
        private const val LONGEST_ANSWER = 700

        fun load(path: String, gpu: Boolean, cache: String, threads: Int? = null): TodoModel {
            ExperimentalFlags.enableBenchmark = true
            val began = System.nanoTime()
            val engine = Engine(
                EngineConfig(
                    modelPath = path,
                    backend = if (gpu) Backend.GPU() else Backend.CPU(threads),
                    maxNumTokens = CONTEXT,
                    cacheDir = cache,
                ),
            )
            try {
                engine.initialize()
            } catch (failure: Throwable) {
                runCatching { engine.close() }
                throw failure
            }
            return TodoModel(engine, (System.nanoTime() - began) / 1_000_000)
        }
    }
}
