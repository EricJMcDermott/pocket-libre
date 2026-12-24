package org.pocketlibre.todotest.core

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One finished exchange shown to the model before the real one. */
data class Example(val transcript: String, val answer: String)

object Prompt {
    /** Goes up whenever the wording changes, so that results are never mixed by accident. */
    const val VERSION = 3
    const val MOST_PER_PART = 12
    const val OPEN = "open"
    private const val LONGEST_TASK = 120

    fun render(line: Line): String = buildString {
        append('s').append(line.number).append(' ')
        line.speaker?.let { append(it).append(": ") }
        append(line.text)
    }

    fun user(part: Part): String = part.lines.joinToString("\n", transform = ::render)

    fun system(language: Language): String = when (language) {
        Language.GERMAN -> GERMAN
        Language.ITALIAN -> ITALIAN
        Language.ENGLISH -> ENGLISH
    }

    /** Every task the examples name, for noticing when a model repeats one instead of reading the transcript. */
    val exampleTasks: Set<String> by lazy {
        val task = Regex("""\{"task":"([^"]+)"""")
        Language.entries.flatMapTo(HashSet()) { language -> examples(language).flatMap { example -> task.findAll(example.answer).map { it.groupValues[1] } } }
    }

    fun examples(language: Language): List<Example> = when (language) {
        Language.GERMAN -> listOf(
            Example("s1 Der Urlaub war richtig schön.\ns2 Wir waren jeden Tag am Meer und haben viel gelesen.", NOTHING),
            Example(
                """
                s1 Anna: Hast du das Protokoll schon verschickt?
                s2 Ben: Ja, das ging gestern raus.
                s3 Anna: Gut. Die Schlüssel brauchen wir noch. Holst du die bei Frau Brandt?
                s4 Ben: Klar, mach ich am Montag.
                s5 Anna: Die Lampen wollte ich bestellen, aber das lassen wir.
                s6 Ben: Okay. Dann schreibe ich noch dem Hausmeister wegen der Heizung.
                s7 Anna: Und irgendwann müsste man hier mal streichen.
                """.trimIndent(),
                answer("Protokoll verschicken", "Am Montag die Schlüssel bei Frau Brandt holen", "Lampen bestellen", "Dem Hausmeister wegen der Heizung schreiben", "Hier streichen"),
            ),
        )
        Language.ITALIAN -> listOf(
            Example("s1 La vacanza è stata bellissima.\ns2 Eravamo al mare tutti i giorni e abbiamo letto tanto.", NOTHING),
            Example(
                """
                s1 Anna: Hai già mandato il verbale?
                s2 Ben: Sì, è partito ieri.
                s3 Anna: Bene. Ci servono ancora le chiavi. Vai tu a prenderle dalla signora Brandi?
                s4 Ben: Certo, ci vado lunedì.
                s5 Anna: Le lampade le volevo ordinare, ma lasciamo perdere.
                s6 Ben: Va bene. Allora scrivo anche al custode per il riscaldamento.
                s7 Anna: E prima o poi qui bisognerebbe imbiancare.
                """.trimIndent(),
                answer("Mandare il verbale", "Lunedì prendere le chiavi dalla signora Brandi", "Ordinare le lampade", "Scrivere al custode per il riscaldamento", "Imbiancare qui"),
            ),
        )
        Language.ENGLISH -> listOf(
            Example("s1 The holiday was lovely.\ns2 We were at the sea every day and read a lot.", NOTHING),
            Example(
                """
                s1 Anna: Have you sent the minutes yet?
                s2 Ben: Yes, they went out yesterday.
                s3 Anna: Good. We still need the keys. Can you get them from Mrs Brand?
                s4 Ben: Sure, I'll do that on Monday.
                s5 Anna: I was going to order the lamps, but let's leave it.
                s6 Ben: Okay. Then I'll write to the caretaker about the heating as well.
                s7 Anna: And someday somebody should repaint this place.
                """.trimIndent(),
                answer("Send the minutes", "Get the keys from Mrs Brand on Monday", "Order the lamps", "Write to the caretaker about the heating", "Repaint this place"),
            ),
        )
    }

    private const val NOTHING = """{"todos":[]}"""

    /** All three examples are the same conversation, so only the words differ. */
    private fun answer(vararg tasks: String) = listOf("s2" to "done", "s4" to "open", "s5" to "cancelled", "s6" to "open", "s7" to "idea").zip(tasks)
        .joinToString(",", """{"todos":[""", "]}") { (at, task) -> """{"task":"$task","line":"${at.first}","status":"${at.second}"}""" }

    private const val GERMAN = """Du findest Aufgaben in Mitschriften gesprochener Aufnahmen. Die Mitschrift kommt aus einer Spracherkennung und kann Fehler enthalten. Jede Zeile beginnt mit ihrer Nummer, zum Beispiel s12.
Geh die Mitschrift von der ersten bis zur letzten Zeile durch und nenne jede Aufgabe, die jemand übernimmt oder um die jemand gebeten wird und zusagt. Gib jeder einen Status:
"open": muss nach der Aufnahme noch getan werden
"done": schon erledigt, bezahlt, verschickt oder gebucht
"cancelled": abgesagt, verschoben oder nicht nötig
"idea": Wunsch, Scherz, Wenn-dann, allgemeiner Rat oder Erzählung von früher
"task": kurz, auf Deutsch, mit Verb, was genau zu tun ist, nur was in der Mitschrift steht. "line": die Zeile, in der es zugesagt wird.
Jede Aufgabe nur einmal. Viele Aufnahmen enthalten keine Aufgaben, dann ist die Liste leer. Antworte nur mit JSON."""

    private const val ITALIAN = """Trovi le cose da fare nelle trascrizioni di registrazioni vocali. La trascrizione viene da un riconoscimento vocale e può contenere errori. Ogni riga inizia con il suo numero, per esempio s12.
Scorri la trascrizione dalla prima all'ultima riga e indica ogni cosa da fare di cui qualcuno si incarica, o che gli viene chiesta e che accetta. Dai a ognuna uno stato:
"open": è ancora da fare dopo la registrazione
"done": già fatta, pagata, inviata o prenotata
"cancelled": annullata, rimandata o non necessaria
"idea": desiderio, scherzo, ipotesi, consiglio generico o racconto del passato
"task": breve, in italiano, con un verbo, che cosa esattamente è da fare, solo ciò che c'è nella trascrizione. "line": la riga in cui viene promessa.
Ogni cosa da fare una sola volta. Molte registrazioni non contengono niente da fare, allora la lista è vuota. Rispondi solo con JSON."""

    private const val ENGLISH = """You find tasks in transcripts of voice recordings. The transcript comes from speech recognition and can contain mistakes. Every line starts with its number, for example s12.
Go through the transcript from the first line to the last and list every task that somebody takes on, or is asked to do and agrees to. Give each one a status:
"open": still has to be done after the recording
"done": already done, paid, sent or booked
"cancelled": dropped, postponed or not needed
"idea": a wish, a joke, an if, general advice or a story about the past
"task": short, in English, with a verb, what exactly is to be done, only what the transcript says. "line": the line where it is promised.
List each task only once. Many recordings contain no tasks, then the list is empty. Answer only with JSON."""

    /** The runtime holds the model to this while it writes, so a line number that was not shown cannot come out. */
    fun schema(part: Part): String = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("todos") {
                put("type", "array")
                put("maxItems", MOST_PER_PART)
                putJsonObject("items") {
                    put("type", "object")
                    // The task comes first: starting with a line number, LFM3 walks through the lines instead of looking for tasks.
                    putJsonObject("properties") {
                        putJsonObject("task") {
                            put("type", "string")
                            put("minLength", 3)
                            put("maxLength", LONGEST_TASK)
                        }
                        putJsonObject("line") {
                            put("type", "string")
                            putJsonArray("enum") { part.lines.forEach { add("s${it.number}") } }
                        }
                        putJsonObject("status") {
                            put("type", "string")
                            putJsonArray("enum") { add(OPEN); add("done"); add("cancelled"); add("idea") }
                        }
                    }
                    putJsonArray("required") { add("task"); add("line"); add("status") }
                    put("additionalProperties", false)
                }
            }
        }
        putJsonArray("required") { add("todos") }
        put("additionalProperties", false)
    }.toString()
}
