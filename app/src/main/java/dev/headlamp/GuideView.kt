package dev.headlamp

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.LruCache
import android.view.View
import java.util.Date

/** Draws everything except the video, on a 1920x1080 grid. Nothing moves unless something changed. */
class GuideView(context: Context) : View(context) {
    enum class Mode { GUIDE, WATCH, ABOUT }

    var mode = Mode.GUIDE
    var channels: List<Channel> = emptyList()
    var programmes: (String) -> List<Programme>? = { null }
    var selected = 0
    var windowStart = 0L
    var now = 0L
    var tuned: Channel? = null
    var onAirTitle = ""
    var musicCredit = ""
    var card: String? = null
    var pictureUp = false
    var paused = false
    var bannerUp = false
    var notice: String? = null

    private val type = Typeface.createFromAsset(context.assets, "vt323.ttf")
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = type }
    private val fill = Paint()
    private val box = RectF()
    private val night = LinearGradient(0f, 0f, 0f, H, 0xFF2B1270.toInt(), 0xFF12063C.toInt(), Shader.TileMode.CLAMP)
    private val dusk = LinearGradient(0f, 0f, 0f, H, 0xFF20308C.toInt(), 0xFF0C1450.toInt(), Shader.TileMode.CLAMP)
    private val band = LinearGradient(0f, BAND_TOP, 0f, GRID_TOP, 0xFFE07A10.toInt(), 0xFF8A3C00.toInt(), Shader.TileMode.CLAMP)
    private val clock = DateFormat.getTimeFormat(context)

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(width / W, height / H)
        when (mode) {
            Mode.GUIDE -> guide(canvas)
            Mode.WATCH -> watch(canvas)
            Mode.ABOUT -> about(canvas)
        }
        canvas.restore()
    }

    private fun guide(c: Canvas) {
        // Paint around the preview so the video shows through.
        shade(night)
        val p = PREVIEW
        c.drawRect(0f, 0f, W, p.top, fill)
        c.drawRect(0f, p.top, p.left, p.bottom, fill)
        c.drawRect(p.right, p.top, W, p.bottom, fill)
        c.drawRect(0f, p.bottom, W, H, fill)
        fill.shader = null
        frame(c, p)
        if (!pictureUp || card != null) {
            fill.color = BLUE_DARK
            c.drawRect(p, fill)
            val words = card?.ifEmpty { null } ?: if (tuned == null) "" else "TUNING…"
            block(c, words, p, 44f)
        }

        write(c, "HEADLAMP", 720f, 100f, 60f, YELLOW)
        write(c, time(now), RIGHT, 100f, 60f, WHITE, align = Paint.Align.RIGHT)
        val channel = channels.getOrNull(selected)
        if (channel != null) {
            write(c, "${channel.number}  ${channel.name}", 720f, 190f, 76f, YELLOW, RIGHT - 720f)
            val on = programmes(channel.id)?.find { now in it.startMs until it.endMs }
            if (on != null) {
                write(c, titled(on), 720f, 256f, 52f, WHITE, RIGHT - 720f)
                write(c, "${time(on.startMs)} to ${time(on.endMs)}", 720f, 306f, 42f, PALE)
            }
            paragraph(c, channel.description, 720f, 362f, RIGHT - 720f, 40f, PALE, 3)
        }

        shade(band)
        c.drawRect(0f, BAND_TOP, W, GRID_TOP, fill)
        fill.shader = null
        val perMs = (RIGHT - GRID_LEFT) / WINDOW_MS
        for (i in 0 until (WINDOW_MS / HALF_HOUR).toInt()) {
            val at = windowStart + i * HALF_HOUR
            write(c, time(at), GRID_LEFT + 12f + i * HALF_HOUR * perMs, BAND_TOP + 48f, 48f, WHITE)
        }

        if (channels.isEmpty()) {
            write(c, notice ?: "Reading the schedule…", LEFT, GRID_TOP + 80f, 56f, YELLOW)
        }
        val first = (selected - ROWS / 2).coerceIn(0, (channels.size - ROWS).coerceAtLeast(0))
        for (row in 0 until ROWS) {
            val ch = channels.getOrNull(first + row) ?: break
            val top = GRID_TOP + 8f + row * ROW_H
            val chosen = first + row == selected
            box.set(LEFT, top, GRID_LEFT - 6f, top + ROW_H - 6f)
            tile(c, box, if (chosen) ORANGE else BLUE)
            write(c, "${ch.number}", LEFT + 14f, top + 54f, 48f, YELLOW)
            write(c, ch.name, LEFT + 84f, top + 54f, 40f, WHITE, GRID_LEFT - LEFT - 104f)
            val list = programmes(ch.id)
            if (list == null) {
                box.set(GRID_LEFT, top, RIGHT, top + ROW_H - 6f)
                tile(c, box, BLUE_DARK)
                write(c, "…", GRID_LEFT + 14f, top + 54f, 44f, PALE)
                continue
            }
            for (show in list) {
                if (show.endMs <= windowStart || show.startMs >= windowStart + WINDOW_MS) continue
                val from = GRID_LEFT + (show.startMs - windowStart).coerceAtLeast(0) * perMs
                val to = GRID_LEFT + (show.endMs - windowStart).coerceAtMost(WINDOW_MS) * perMs
                box.set(from, top, (to - 6f).coerceAtLeast(from + 2f), top + ROW_H - 6f)
                val live = now in show.startMs until show.endMs
                tile(c, box, if (chosen && live) ORANGE else if (live) BLUE else BLUE_DARK)
                val room = box.width() - 24f
                if (room > 40f) write(c, titled(show), from + 14f, top + 54f, 44f, if (chosen) YELLOW else WHITE, room)
            }
        }
        notice?.takeIf { channels.isNotEmpty() }?.let { write(c, it, RIGHT, H - 34f, 34f, YELLOW, align = Paint.Align.RIGHT) }
        write(c, CREDIT, LEFT, H - 34f, 34f, PALE)
    }

    private fun watch(c: Canvas) {
        val whole = RectF(0f, 0f, W, H)
        val words = card
        if (words != null || !pictureUp) {
            shade(dusk)
            c.drawRect(whole, fill)
            fill.shader = null
            if (words != null) {
                block(c, words, RectF(200f, 160f, W - 200f, H - 220f), 84f)
                if (musicCredit.isNotEmpty()) write(c, "Music: $musicCredit", LEFT, H - 70f, 36f, PALE, RIGHT - LEFT)
            } else {
                block(c, notice ?: "TUNING…", RectF(200f, 160f, W - 200f, H - 320f), 84f)
            }
        }
        val ch = tuned ?: return
        if (!bannerUp && !paused && (pictureUp || words != null)) return
        box.set(LEFT, H - 250f, RIGHT, H - 70f)
        tile(c, box, BLUE)
        frame(c, box)
        write(c, "${ch.number}", LEFT + 36f, H - 126f, 128f, YELLOW)
        write(c, ch.name, LEFT + 230f, H - 176f, 60f, YELLOW, 1100f)
        write(c, onAirTitle, LEFT + 230f, H - 110f, 52f, WHITE, RIGHT - LEFT - 270f)
        write(c, if (paused) "PAUSED" else time(now), RIGHT - 36f, H - 176f, 56f, WHITE, align = Paint.Align.RIGHT)
    }

    private fun about(c: Canvas) {
        shade(night)
        c.drawRect(0f, 0f, W, H, fill)
        fill.shader = null
        write(c, "HEADLAMP", LEFT, 170f, 120f, YELLOW)
        write(c, "A fan-made tribute to Spelunkr, built for slower TVs.", LEFT, 250f, 52f, WHITE)
        val lines = listOf(
            "The channels and schedule are the work of Spelunkr.tv." to WHITE,
            "Watch, pitch a tape or leave a tip: spelunkr.tv" to YELLOW,
            "" to WHITE,
            "The videos are streamed from the Internet Archive, a non-profit library." to WHITE,
            "Donate: archive.org/donate" to YELLOW,
            "" to WHITE,
            "Headlamp is unofficial. Neither of them made or endorsed it." to PALE,
            "Lettering: VT323 by Peter Hull, under the SIL Open Font License." to PALE,
        )
        lines.forEachIndexed { i, (line, color) -> write(c, line, LEFT, 370f + i * 62f, 48f, color) }
        write(c, "Press Back to return", LEFT, H - 70f, 44f, PALE)
    }

    private fun shade(with: Shader) {
        // A see-through colour left from earlier would dim the gradient.
        fill.color = SHADOW
        fill.shader = with
    }

    private fun tile(c: Canvas, r: RectF, color: Int) {
        fill.color = color
        c.drawRect(r, fill)
        fill.color = 0x40FFFFFF
        c.drawRect(r.left, r.top, r.right, r.top + 3f, fill)
        fill.color = 0x50000000
        c.drawRect(r.left, r.bottom - 3f, r.right, r.bottom, fill)
    }

    private fun frame(c: Canvas, r: RectF) {
        fill.color = WHITE
        c.drawRect(r.left - 5f, r.top - 5f, r.right + 5f, r.top, fill)
        c.drawRect(r.left - 5f, r.bottom, r.right + 5f, r.bottom + 5f, fill)
        c.drawRect(r.left - 5f, r.top, r.left, r.bottom, fill)
        c.drawRect(r.right, r.top, r.right + 5f, r.bottom, fill)
    }

    private fun titled(p: Programme) = if (p.year.isEmpty()) p.title else "${p.title} (${p.year})"

    private fun write(c: Canvas, words: String, x: Float, y: Float, size: Float, color: Int, room: Float = 0f, align: Paint.Align = Paint.Align.LEFT) {
        text.textSize = size
        text.textAlign = align
        val shown = if (room > 0f) fitted(words, size, room) else words
        text.color = SHADOW
        c.drawText(shown, x + 3f, y + 3f, text)
        text.color = color
        c.drawText(shown, x, y, text)
    }

    private data class Fit(val words: String, val size: Float, val room: Float)

    // Measuring text is the slowest part of a redraw, and nearly all of it repeats.
    private val fits = LruCache<Fit, String>(600)
    private val wraps = LruCache<Fit, List<String>>(60)
    private val times = LruCache<Long, String>(120)

    private fun time(at: Long): String {
        val minute = at / 60_000
        return times[minute] ?: clock.format(Date(at)).also { times.put(minute, it) }
    }

    private fun fitted(words: String, size: Float, room: Float): String {
        val key = Fit(words, size, room)
        return fits[key] ?: TextUtils.ellipsize(words, text, room, TextUtils.TruncateAt.END).toString().also { fits.put(key, it) }
    }

    private fun wrap(words: String, room: Float, size: Float): List<String> {
        val key = Fit(words, size, room)
        return wraps[key] ?: measureWrap(words, room, size).also { wraps.put(key, it) }
    }

    private fun measureWrap(words: String, room: Float, size: Float): List<String> {
        text.textSize = size
        val out = ArrayList<String>()
        for (part in words.split('\n')) {
            var line = ""
            for (word in part.split(' ')) {
                val longer = if (line.isEmpty()) word else "$line $word"
                if (line.isNotEmpty() && text.measureText(longer) > room) {
                    out += line
                    line = word
                } else {
                    line = longer
                }
            }
            out += line
        }
        return out
    }

    private fun paragraph(c: Canvas, words: String, x: Float, y: Float, room: Float, size: Float, color: Int, most: Int) {
        val lines = wrap(words, room, size)
        lines.take(most).forEachIndexed { i, line ->
            val shown = if (i == most - 1 && lines.size > most) "$line…" else line
            write(c, shown, x, y + i * size, size, color, room)
        }
    }

    /** Centred lines, made smaller if they would not fit. */
    private fun block(c: Canvas, words: String, area: RectF, largest: Float) {
        var size = largest
        var lines = wrap(words, area.width() - 40f, size)
        while (lines.size * size > area.height() - 20f && size > 24f) {
            size -= 6f
            lines = wrap(words, area.width() - 40f, size)
        }
        val top = area.centerY() - (lines.size - 1) * size / 2 + size * 0.3f
        lines.forEachIndexed { i, line -> write(c, line, area.centerX(), top + i * size, size, YELLOW, align = Paint.Align.CENTER) }
    }

    companion object {
        const val W = 1920f
        const val H = 1080f
        const val HALF_HOUR = 1_800_000L
        const val WINDOW_MS = 4 * HALF_HOUR
        val PREVIEW = RectF(96f, 54f, 656f, 474f)
        private const val CREDIT = "Channels and schedule by Spelunkr.tv. Videos from the Internet Archive."
        private const val LEFT = 96f
        private const val RIGHT = 1824f
        private const val GRID_LEFT = 516f
        private const val BAND_TOP = 500f
        private const val GRID_TOP = 566f
        private const val ROWS = 5
        private const val ROW_H = 88f
        private const val YELLOW = 0xFFFFF000.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val PALE = 0xFFC4CCF4.toInt()
        private const val BLUE = 0xFF2A4FB0.toInt()
        private const val BLUE_DARK = 0xFF1A2C78.toInt()
        private const val ORANGE = 0xFFC25A00.toInt()
        private const val SHADOW = 0xFF000000.toInt()
    }
}
