package dev.headlamp

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Downloads Spelunkr's public schedule files and hands them to the engine.
 *
 * Schedule files never change once published, so each is downloaded once and kept.
 */
class Feed(private val dir: File) {
    /** Added to this device's clock to get the real time; TVs are often a little off. */
    @Volatile var clockOffset = 0L
        private set

    @Volatile var musicBase = "https://audio.spelunkr.tv/bumps/"
        private set

    private val loaded = HashMap<String, String>()
    private val workers = Executors.newFixedThreadPool(3)

    fun now() = System.currentTimeMillis() + clockOffset

    /** The last lineup seen, so the guide can appear before the network answers. */
    fun saved(): ByteArray? = File(dir, LINEUP).takeIf { it.exists() }?.readBytes()

    fun latest(): ByteArray = download(LINEUP).also { write(File(dir, LINEUP), it) }

    fun channels(lineup: ByteArray): List<Channel> = entries(lineup).map {
        Channel(it.getString("id"), it.getInt("dial"), it.getString("name"), it.optString("description"))
    }

    /** Loads every channel whose schedule is new, `first` before the rest. Blocks until done. */
    fun load(lineup: ByteArray, first: String?, onReady: (String) -> Unit) {
        val files = HashSet<String>()
        val jobs = entries(lineup).sortedBy { it.getString("id") != first }.map { entry ->
            workers.submit {
                val id = entry.getString("id")
                val versions = entry.getJSONArray("versions")
                val signature = versions.toString()
                if (synchronized(loaded) { loaded[id] } == signature) return@submit
                try {
                    val parts = parts(versions, files)
                    val problem = Engine.loadChannel(id, parts)
                    if (problem != null) throw IOException(problem)
                    synchronized(loaded) { loaded[id] = signature }
                    onReady(id)
                } catch (e: Exception) {
                    Log.w(TAG, "$id did not load", e)
                }
            }
        }
        jobs.forEach(Future<*>::get)
        if (jobs.isNotEmpty() && files.isNotEmpty()) tidy(lineup)
    }

    private fun entries(lineup: ByteArray): List<JSONObject> {
        val json = JSONObject(lineup.decodeToString())
        musicBase = json.optString("audioBase", musicBase)
        val list = json.getJSONArray("channels")
        return List(list.length()) { list.getJSONObject(it) }
            .filter { !it.isNull("dial") && !it.optBoolean("debugOnly") && !it.optBoolean("comingSoon") }
            .sortedBy { it.getInt("dial") }
    }

    private fun parts(versions: JSONArray, files: HashSet<String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write('['.code)
        for (i in 0 until versions.length()) {
            val pointer = versions.getJSONObject(i)
            val path = pointer.getString("manifest")
            val manifest = kept(path)
            // The platform file's name is near the end of a large file; no need to parse it all twice.
            val platform = PLATFORM.find(manifest.decodeToString())?.groupValues?.get(1)
            synchronized(files) { files += listOfNotNull(path, platform) }
            if (i > 0) out.write(','.code)
            out.write("""{"pointer":$pointer,"manifest":""".toByteArray())
            out.write(manifest)
            out.write(""","platform":""".toByteArray())
            out.write(platform?.let(::kept) ?: "null".toByteArray())
            out.write('}'.code)
        }
        out.write(']'.code)
        return out.toByteArray()
    }

    private fun kept(path: String): ByteArray {
        require(SAFE_PATH.matches(path) && ".." !in path) { "unexpected file $path" }
        val file = File(dir, path)
        if (file.exists()) return file.readBytes()
        return download(path).also { write(file, it) }
    }

    /** Removes schedule files no channel uses any more. */
    private fun tidy(lineup: ByteArray) {
        val wanted = entries(lineup).flatMap { e ->
            val v = e.getJSONArray("versions")
            List(v.length()) { v.getJSONObject(it).getString("manifest") }
        }.toSet()
        File(dir, "manifests").walkBottomUp().filter { it.isFile && it.relativeTo(dir).invariantSeparatorsPath !in wanted }.forEach { it.delete() }
    }

    private fun write(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val part = File.createTempFile("part", null, file.parentFile)
        part.writeBytes(bytes)
        if (!part.renameTo(file)) part.delete()
    }

    private fun download(path: String): ByteArray {
        val link = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            link.connectTimeout = 10_000
            link.readTimeout = 15_000
            link.setRequestProperty("User-Agent", USER_AGENT)
            if (link.responseCode != 200) throw IOException("$path: HTTP ${link.responseCode}")
            val sent = link.date
            if (path == LINEUP && sent > 0) {
                val gap = sent - System.currentTimeMillis()
                // The header is only good to a second or so; ignore small differences.
                clockOffset = if (gap in -2_000..2_000) 0 else gap
            }
            return link.inputStream.use { it.readBytes() }
        } finally {
            link.disconnect()
        }
    }

    companion object {
        const val USER_AGENT = "Headlamp/0.1 (unofficial Spelunkr client)"
        private const val TAG = "Headlamp"
        private const val BASE = "https://spelunkr.tv/broadcast/"
        private const val LINEUP = "lineup.json"
        private val PLATFORM = Regex(""""platform"\s*:\s*"(platform/[^"]+)"""")
        private val SAFE_PATH = Regex("(manifests|platform)/[A-Za-z0-9_./-]+\\.json")
    }
}
