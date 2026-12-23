package dev.headlamp

import org.json.JSONArray
import org.json.JSONObject

/** The Rust schedule engine. Calls can take a moment while channels load, so keep them off the UI thread. */
object Engine {
    init {
        System.loadLibrary("headlamp_engine")
    }

    @JvmStatic private external fun load(id: ByteArray, parts: ByteArray): ByteArray?
    @JvmStatic private external fun guide(id: ByteArray, from: Long, to: Long): ByteArray?
    @JvmStatic private external fun now(id: ByteArray, at: Long): ByteArray?

    /** Returns null on success, or what went wrong. */
    fun loadChannel(id: String, parts: ByteArray): String? = load(id.toByteArray(), parts)?.decodeToString()

    fun programmes(id: String, from: Long, to: Long): List<Programme>? {
        val list = JSONArray(guide(id.toByteArray(), from, to)?.decodeToString() ?: return null)
        return List(list.length()) {
            val p = list.getJSONObject(it)
            Programme(p.getString("t"), p.getString("y"), p.getLong("s"), p.getLong("e"))
        }
    }

    fun onAir(id: String, at: Long): OnAir? {
        val j = JSONObject(now(id.toByteArray(), at)?.decodeToString() ?: return null)
        val cards = j.optJSONArray("cards") ?: JSONArray()
        val audio = j.optJSONObject("audio")
        return OnAir(
            channel = id,
            key = "$id/${j.getString("key")}",
            type = j.getString("type"),
            title = j.optString("title"),
            startMs = j.getLong("startMs"),
            endMs = j.getLong("endMs"),
            tape = j.optString("tape"),
            file = if (j.isNull("file")) "" else j.optString("file"),
            inMs = j.optLong("inMs"),
            next = j.optString("next"),
            cards = List(cards.length()) {
                val c = cards.getJSONObject(it)
                Card(c.getString("text"), c.getLong("from"), c.getLong("to"))
            },
            music = audio?.optString("file").orEmpty(),
            musicCredit = listOfNotNull(audio?.optString("title"), audio?.optString("artist")).filter { it.isNotEmpty() }.joinToString(" / "),
            musicInMs = audio?.optLong("inMs") ?: 0,
        )
    }
}

class Channel(val id: String, val number: Int, val name: String, val description: String)

class Programme(val title: String, val year: String, val startMs: Long, val endMs: Long)

class Card(val text: String, val fromMs: Long, val toMs: Long)

/** What a channel is showing at one moment: a tape, an old commercial, or a break card. */
class OnAir(
    val channel: String,
    val key: String,
    val type: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val tape: String,
    val file: String,
    val inMs: Long,
    val next: String,
    val cards: List<Card>,
    val music: String,
    val musicCredit: String,
    val musicInMs: Long,
) {
    val hasVideo get() = tape.isNotEmpty() && file.isNotEmpty()

    /** Where in the file the broadcast is at `now`. */
    fun position(now: Long) = inMs + (now - startMs).coerceAtLeast(0)
}
