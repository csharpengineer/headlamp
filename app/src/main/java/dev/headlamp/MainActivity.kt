package dev.headlamp

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import dev.headlamp.GuideView.Mode
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity(), Tuner.Listener {
    private lateinit var feed: Feed
    private lateinit var surface: SurfaceView
    private lateinit var view: GuideView
    private var tuner: Tuner? = null

    private val main = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor()
    private val planner = Executors.newSingleThreadExecutor()
    private val shows = ConcurrentHashMap<String, List<Programme>>()
    private val ready = ConcurrentHashMap.newKeySet<String>()
    private val prefs by lazy { getSharedPreferences("headlamp", MODE_PRIVATE) }

    private var ratio = 4f / 3f
    private var plannedFrom = 0L
    private var direction = 1

    private val hideBanner = Runnable {
        view.bannerUp = false
        view.invalidate()
    }
    private val everyMinute = object : Runnable {
        override fun run() {
            keepTime()
            main.postDelayed(this, 15_000)
        }
    }
    private val lookForNews = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, 600_000)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        feed = Feed(File(filesDir, "schedule"))
        surface = SurfaceView(this)
        view = GuideView(this).apply {
            programmes = shows::get
            isFocusable = true
        }
        setContentView(
            FrameLayout(this).apply {
                addView(surface)
                addView(view)
                addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) post(::placeVideo) }
            },
        )
        view.requestFocus()
    }

    override fun onStart() {
        super.onStart()
        tuner = Tuner(this, feed, surface).also { it.listener = this }
        main.post(everyMinute)
        main.post(lookForNews)
        view.tuned?.let { tune(it) }
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacksAndMessages(null)
        tuner?.release()
        tuner = null
    }

    override fun onDestroy() {
        super.onDestroy()
        loader.shutdownNow()
        planner.shutdownNow()
    }

    // Schedule

    private fun refresh() {
        val favourite = view.tuned?.id ?: prefs.getString("channel", null)
        loader.execute {
            if (view.channels.isEmpty()) feed.saved()?.let { attempt { take(it, favourite) } }
            val problem = attempt { take(feed.latest(), favourite) }
            main.post {
                view.notice = if (problem == null) null else if (view.channels.isEmpty()) "Can't reach Spelunkr. Trying again soon." else "Offline: showing the last known schedule"
                if (problem != null) {
                    main.removeCallbacks(lookForNews)
                    main.postDelayed(lookForNews, 30_000)
                }
                view.invalidate()
            }
        }
    }

    private fun attempt(work: () -> Unit): Exception? = try {
        work()
        null
    } catch (e: Exception) {
        Log.w("Headlamp", "schedule", e)
        e
    }

    private fun take(lineup: ByteArray, favourite: String?) {
        val list = feed.channels(lineup)
        main.post { showChannels(list, favourite) }
        feed.load(lineup, favourite) { id ->
            ready += id
            plan(id)
            main.post { if (tuner != null && view.tuned == null && (favourite == null || id == favourite)) start(id) }
        }
        main.post { if (tuner != null && view.tuned == null) ready.firstOrNull()?.let(::start) }
    }

    private fun showChannels(list: List<Channel>, favourite: String?) {
        val chosen = view.channels.getOrNull(view.selected)?.id ?: favourite
        view.channels = list
        view.selected = list.indexOfFirst { it.id == chosen }.coerceAtLeast(0)
        view.tuned = view.tuned?.let { t -> list.find { it.id == t.id } ?: t }
        keepTime()
    }

    private fun start(id: String) {
        view.channels.find { it.id == id }?.let(::tune)
    }

    /** Works out a channel's listings in the background. */
    private fun plan(id: String) {
        val from = halfHour(feed.now())
        planner.execute {
            attempt { Engine.programmes(id, from, from + AHEAD_MS + GuideView.WINDOW_MS)?.let { shows[id] = it } }
            main.post { if (view.mode == Mode.GUIDE) view.invalidate() }
        }
    }

    private fun keepTime() {
        view.now = feed.now()
        val start = halfHour(view.now)
        if (start != plannedFrom) {
            if (view.windowStart == plannedFrom || view.windowStart < start) view.windowStart = start
            if (plannedFrom != 0L) ready.forEach(::plan)
            plannedFrom = start
        }
        view.invalidate()
    }

    private fun halfHour(at: Long) = at - at % GuideView.HALF_HOUR

    // Remote

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        val used = when (view.mode) {
            Mode.GUIDE -> guideKey(code, event)
            Mode.WATCH -> watchKey(code, event)
            Mode.ABOUT -> aboutKey(code)
        }
        return used || super.onKeyDown(code, event)
    }

    private fun guideKey(code: Int, event: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> move(-1)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> move(1)
            KeyEvent.KEYCODE_DPAD_LEFT -> slide(-GuideView.HALF_HOUR)
            KeyEvent.KEYCODE_DPAD_RIGHT -> slide(GuideView.HALF_HOUR)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (event.repeatCount == 0) {
                val channel = view.channels.getOrNull(view.selected) ?: return true
                if (channel.id != view.tuned?.id) tune(channel)
                show(Mode.WATCH)
                banner()
            }
            KeyEvent.KEYCODE_MENU -> show(Mode.ABOUT)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> tuner?.togglePause()
            else -> return false
        }
        return true
    }

    private fun watchKey(code: Int, event: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> flip(-1)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> flip(1)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> banner()
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (event.repeatCount == 0) tuner?.togglePause()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BACK -> {
                view.selected = view.channels.indexOfFirst { it.id == view.tuned?.id }.coerceAtLeast(0)
                show(Mode.GUIDE)
            }
            else -> return false
        }
        return true
    }

    private fun aboutKey(code: Int): Boolean {
        if (code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_MENU && code != KeyEvent.KEYCODE_DPAD_CENTER) return false
        show(Mode.GUIDE)
        return true
    }

    private fun move(by: Int) {
        if (view.channels.isEmpty()) return
        direction = by
        view.selected = (view.selected + by).mod(view.channels.size)
        chooseNeighbours()
        view.invalidate()
    }

    private fun slide(by: Long) {
        val start = halfHour(view.now)
        view.windowStart = (view.windowStart + by).coerceIn(start, start + AHEAD_MS)
        view.invalidate()
    }

    private fun flip(by: Int) {
        if (view.channels.isEmpty()) return
        direction = by
        view.selected = (view.channels.indexOfFirst { it.id == view.tuned?.id } + by).mod(view.channels.size)
        tune(view.channels[view.selected])
        banner()
    }

    private fun tune(channel: Channel) {
        view.tuned = channel
        prefs.edit().putString("channel", channel.id).apply()
        chooseNeighbours()
        tuner?.tune(channel.id)
    }

    /** In the guide, get the highlighted channel ready; while watching, the ones either side. */
    private fun chooseNeighbours() {
        val size = view.channels.size
        if (size == 0) return
        val near = if (view.mode == Mode.GUIDE) listOf(0, direction) else listOf(direction, -direction)
        tuner?.neighbours = near.map { view.channels[(view.selected + it).mod(size)].id }
    }

    private fun banner() {
        view.now = feed.now()
        view.bannerUp = true
        main.removeCallbacks(hideBanner)
        main.postDelayed(hideBanner, 5_000)
        view.invalidate()
    }

    private fun show(mode: Mode) {
        view.mode = mode
        view.now = feed.now()
        chooseNeighbours()
        placeVideo()
        view.invalidate()
    }

    // Picture

    override fun onTunerChanged() {
        val t = tuner ?: return
        val air = t.air
        view.card = if (t.trouble) "This tape won't play.\nThe next programme will start on time." else t.card()
        view.pictureUp = t.pictureUp
        view.paused = t.paused
        view.musicCredit = air?.musicCredit.orEmpty()
        view.onAirTitle = when (air?.type) {
            null -> ""
            "video" -> air.title
            "ad" -> "Commercial break"
            else -> "Station break"
        }
        view.invalidate()
    }

    override fun onVideoShape(ratio: Float) {
        if (this.ratio == ratio) return
        this.ratio = ratio
        placeVideo()
    }

    /** Fits the picture, undistorted, in the preview or the whole screen. */
    private fun placeVideo() {
        val scale = view.width / GuideView.W
        if (scale == 0f) return
        val p = GuideView.PREVIEW
        val whole = view.mode != Mode.GUIDE
        val left = if (whole) 0f else p.left * scale
        val top = if (whole) 0f else p.top * scale
        val wide = if (whole) view.width.toFloat() else p.width() * scale
        val high = if (whole) view.height.toFloat() else p.height() * scale
        val w = minOf(wide, high * ratio)
        val h = minOf(high, wide / ratio)
        surface.layoutParams = FrameLayout.LayoutParams(w.roundToInt(), h.roundToInt()).apply {
            leftMargin = (left + (wide - w) / 2).roundToInt()
            topMargin = (top + (high - h) / 2).roundToInt()
        }
    }

    private companion object {
        /** How far ahead the guide scrolls. */
        const val AHEAD_MS = 6 * 3_600_000L
    }
}
