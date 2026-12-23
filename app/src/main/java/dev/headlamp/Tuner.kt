package dev.headlamp

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Plays the tuned channel and keeps the likely next ones paused and buffered.
 *
 * "Air time" is the broadcast moment on screen. It may trail the real time by up to a minute,
 * because starting from what is already buffered is much quicker than fetching the exact second.
 * Everything here runs on the main thread except the schedule lookups.
 */
@OptIn(UnstableApi::class)
class Tuner(context: Context, private val feed: Feed, private val surface: SurfaceView) {
    interface Listener {
        fun onTunerChanged()
        fun onVideoShape(ratio: Float)
    }

    private inner class Slot(val player: ExoPlayer) : Player.Listener {
        var air: OnAir? = null
        var airAt = 0L
        var failed = false
        var shown = false
        var ratio = 4f / 3f
        private var anchorAir = 0L
        private var anchorClock = 0L

        init {
            player.addListener(this)
            player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        }

        /** The broadcast moment this slot is at. */
        fun airTime(): Long {
            val a = air ?: return feed.now()
            if (this !== active) return airAt
            if (a.hasVideo && !failed) return a.startMs + player.currentPosition - a.inMs
            return anchorAir + (if (paused) 0 else SystemClock.elapsedRealtime() - anchorClock)
        }

        fun anchor(at: Long) {
            anchorAir = at
            anchorClock = SystemClock.elapsedRealtime()
        }

        fun load(a: OnAir, at: Long) {
            air = a
            airAt = at
            failed = false
            shown = false
            player.playWhenReady = false
            val url = address(a)
            if (url == null) {
                player.stop()
                player.clearMediaItems()
                return
            }
            val from = if (a.hasVideo) a.position(at) else a.musicInMs + (at - a.startMs).coerceAtLeast(0)
            player.setMediaSource(sources.createMediaSource(MediaItem.fromUri(url)), from)
            player.prepare()
        }

        /** Moves a waiting slot forward so it does not fall far behind. */
        fun refresh(at: Long) {
            val a = air ?: return
            airAt = at
            if (a.hasVideo) player.seekTo(a.position(at))
        }

        override fun onRenderedFirstFrame() {
            if (this !== active) return
            shown = true
            if (tunedClock > 0) Log.i(TAG, "tuned $tuned in ${SystemClock.elapsedRealtime() - tunedClock} ms, ${if (tunedWarm) "ready" else "cold"}")
            tunedClock = 0
            retries = 0
            listener?.onTunerChanged()
        }

        override fun onVideoSizeChanged(size: VideoSize) {
            if (size.width == 0 || size.height == 0) return
            ratio = size.width * size.pixelWidthHeightRatio / size.height
            if (this === active) listener?.onVideoShape(ratio)
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "${air?.key} ${error.errorCodeName}")
            val at = airTime()
            failed = true
            anchor(at)
            if (this === active) {
                listener?.onTunerChanged()
                if (retries++ < MAX_RETRIES) main.postDelayed({ if (this === active && failed) startAt(feed.now()) }, 3_000)
            }
        }
    }

    var listener: Listener? = null
    var tuned: String? = null
        private set
    var paused = false
        private set

    /** The channels worth having ready, best first. */
    var neighbours: List<String> = emptyList()
        set(value) {
            field = value
            lastUse = SystemClock.elapsedRealtime()
        }

    val air get() = active?.air
    val trouble get() = active?.failed == true
    val pictureUp get() = active?.shown == true

    private val main = Handler(Looper.getMainLooper())
    private val brain = Executors.newSingleThreadExecutor()
    private val sources = ProgressiveMediaSource.Factory(
        DefaultHttpDataSource.Factory().setUserAgent(Feed.USER_AGENT).setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000),
    )
    private val slots = List(3) {
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, 60_000, 700, 2_500)
            .setTargetBufferBytes(12 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        Slot(ExoPlayer.Builder(context).setLoadControl(load).build())
    }
    private var active: Slot? = null
    private var request = 0
    private var looking = false
    private var warming = false
    private var retries = 0
    private var lastUse = 0L
    private var tunedClock = 0L
    private var tunedWarm = false
    private var released = false

    private val tick = object : Runnable {
        override fun run() {
            follow()
            main.postDelayed(this, 250)
        }
    }

    init {
        main.post(tick)
    }

    fun tune(id: String) {
        lastUse = SystemClock.elapsedRealtime()
        tunedClock = lastUse
        retries = 0
        paused = false
        tuned = id
        val now = feed.now()
        val ready = slots.find { it !== active && it.air?.channel == id && !it.failed && now - it.airAt < STALE_MS && it.airAt < it.air!!.endMs }
        tunedWarm = ready != null
        if (ready != null) {
            request++
            looking = false
            activate(ready)
        } else {
            rest()
            startAt(now)
        }
        listener?.onTunerChanged()
    }

    fun togglePause() {
        val slot = active ?: return
        if (!paused) slot.airAt = slot.airTime()
        val at = slot.airTime()
        paused = !paused
        slot.anchor(at)
        slot.player.playWhenReady = !paused
        listener?.onTunerChanged()
    }

    /** The text of the break card on screen, or null when there is a picture. */
    fun card(): String? {
        val slot = active ?: return null
        val a = slot.air ?: return null
        return when (a.type) {
            "break" -> {
                val into = slot.airTime() - a.startMs
                a.cards.firstOrNull { into in it.fromMs until it.toMs }?.text.orEmpty()
            }
            "up-next" -> "Up next\n${a.next}"
            else -> null
        }
    }

    fun release() {
        released = true
        main.removeCallbacksAndMessages(null)
        brain.shutdown()
        slots.forEach { it.player.release() }
    }

    /** Pauses what is on, keeping it buffered in case the viewer comes straight back. */
    private fun rest() {
        val slot = active ?: return
        slot.airAt = slot.airTime()
        active = null
        slot.player.playWhenReady = false
        slot.player.clearVideoSurface()
    }

    private fun activate(slot: Slot) {
        if (active !== slot) rest()
        val at = slot.airAt
        active = slot
        slot.shown = false
        slot.anchor(at)
        slot.player.setVideoSurfaceView(surface)
        slot.player.playWhenReady = !paused
        listener?.onVideoShape(slot.ratio)
        listener?.onTunerChanged()
    }

    private fun startAt(at: Long) {
        val id = tuned ?: return
        val mine = ++request
        looking = true
        look(id, at) { a ->
            if (mine != request) return@look
            looking = false
            if (a == null) return@look
            val slot = slots.filter { it !== active }.minBy { if (it.air == null) 0 else it.airAt }
            slot.load(a, at)
            activate(slot)
        }
    }

    private fun follow() {
        val id = tuned ?: return
        val slot = active
        if (paused || looking) return
        val a = slot?.air
        if (a == null) {
            // The schedule was not ready when the channel was tuned.
            startAt(feed.now())
            return
        }
        val at = slot.airTime()
        val over = a.hasVideo && !slot.failed && slot.player.playbackState == Player.STATE_ENDED
        if (at >= a.endMs || over) {
            val live = feed.now()
            val next = if (abs(live - a.endMs) > MAX_LAG_MS) live else a.endMs
            val ready = slots.find { it !== slot && it.air?.channel == id && it.air?.startMs == next && !it.failed }
            if (ready != null) activate(ready) else startAt(next)
            return
        }
        if (a.type == "break") listener?.onTunerChanged()
        val settled = !a.hasVideo || slot.failed || slot.player.playbackState == Player.STATE_READY
        if (settled) warm(id, a, at)
    }

    private fun warm(id: String, a: OnAir, at: Long) {
        if (warming) return
        val now = feed.now()
        val busy = SystemClock.elapsedRealtime() - lastUse < WARM_FOR_MS
        val wants = buildList {
            if (a.endMs - at < 30_000) add(id to a.endMs)
            if (busy) neighbours.filter { it != id }.forEach { add(it to now) }
        }.take(slots.size - 1)
        val spare = slots.filter { it !== active }.toMutableList()
        for ((channel, time) in wants) {
            val have = spare.find { s -> s.air?.channel == channel && (channel != id || s.air?.startMs == time) }
            if (have != null) {
                spare -= have
                val old = now - have.airAt > REFRESH_MS
                if (channel == id || !old) continue
                if (time < have.air!!.endMs && !have.failed) {
                    have.refresh(time)
                    return
                }
                spare += have
            }
            // Leave slots alone that a later want is already using.
            val slot = spare.firstOrNull { s -> wants.none { it.first == s.air?.channel && it.first != channel } } ?: continue
            warming = true
            look(channel, time) { found ->
                warming = false
                if (found != null && slot !== active) slot.load(found, time)
            }
            return
        }
    }

    private fun look(id: String, at: Long, done: (OnAir?) -> Unit) {
        brain.execute {
            val found = try {
                Engine.onAir(id, at)
            } catch (e: Exception) {
                Log.w(TAG, "$id at $at", e)
                null
            }
            main.post { if (!released) done(found) }
        }
    }

    private fun address(a: OnAir): Uri? = when {
        a.hasVideo -> Uri.parse("https://archive.org/download/${encode(a.tape)}/${encode(a.file)}")
        a.music.isNotEmpty() -> Uri.parse(feed.musicBase + encode(a.music))
        else -> null
    }

    private fun encode(path: String) = path.split('/').joinToString("/", transform = Uri::encode)

    private companion object {
        const val TAG = "Headlamp"
        const val MAX_RETRIES = 2
        const val STALE_MS = 75_000L
        const val REFRESH_MS = 40_000L
        const val MAX_LAG_MS = 90_000L

        /** How long after the last button press to keep neighbours ready, to go easy on the Archive. */
        const val WARM_FOR_MS = 180_000L
    }
}
