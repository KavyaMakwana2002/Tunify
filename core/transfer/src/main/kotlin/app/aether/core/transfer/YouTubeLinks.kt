package app.aether.core.transfer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI
import app.aether.core.model.MediaId

/** Local paths and custom stream identifiers must never enter the share chooser. */
fun publicTrackLink(id: MediaId): String? =
    if (id.source == "ytm") YouTubeLinks.videoId(id.value)?.let(YouTubeLinks::link) else null

/**
 * The YouTube video or playlist a link names, from any of the shapes people paste:
 * music.youtube.com and youtube.com `watch?v=`, `playlist?list=`, `youtu.be/`, `shorts/` and
 * `embed/`, and Tunify's own `ytm:` ids. Also reads public YouTube playlist pages (`ytInitialData`)
 * when a playlist holds videos that YouTube Music hides from its own view.
 */
object YouTubeLinks {
    private val ID = Regex("""[A-Za-z0-9_-]{11}""")
    private val PLAYLIST_ID = Regex("""[A-Za-z0-9_-]{2,128}""")
    private val API_KEY = Regex(""""INNERTUBE_API_KEY"\s*:\s*"([^"]+)"""")
    private val CLIENT_VERSION = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun videoId(text: String?): String? {
        val s = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (s.startsWith("ytm:")) return s.removePrefix("ytm:").takeIf { ID.matches(it) }
        val uri = parseUri(s) ?: return null
        val host = youtubeHost(uri) ?: return null
        val path = uri.rawPath.orEmpty()
        val id = when (host) {
            "youtu.be" -> path.trim('/').substringBefore('/')
            else -> when {
                path == "/watch" -> query(uri.rawQuery, "v")
                path.startsWith("/shorts/") || path.startsWith("/embed/") || path.startsWith("/live/") -> path.split('/').getOrNull(2)
                else -> null
            }
        }
        return id?.takeIf { ID.matches(it) }
    }

    /**
     * The playlist a pasted link names (`youtube.com/playlist?list=…`, `music.youtube.com/playlist?list=…`,
     * or `watch?v=…&list=…`), stripped of any `VL` prefix, or null.
     */
    fun playlistId(text: String?): String? {
        val s = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = parseUri(s) ?: return null
        if (youtubeHost(uri) == null) return null
        val raw = query(uri.rawQuery, "list")?.takeIf { it.isNotEmpty() } ?: return null
        val clean = if (raw.startsWith("VL") && raw.length > 4) raw.removePrefix("VL") else raw
        return clean.takeIf { PLAYLIST_ID.matches(it) }
    }

    fun isYouTube(text: String?): Boolean {
        val uri = parseUri(text) ?: return false
        return youtubeHost(uri) != null
    }

    /** A YouTube Music link to [videoId], as exports write it. */
    fun link(videoId: String): String = "https://music.youtube.com/watch?v=$videoId"

    fun playlistUrl(playlistId: String): String = "https://www.youtube.com/playlist?list=${playlistId.removePrefix("VL")}"

    /** One page read from YouTube's public playlist HTML or its WEB continuation answer. */
    data class PlaylistPage(
        val title: String?,
        val items: List<ImportItem>,
        val continuation: String? = null,
        val apiKey: String? = null,
        val clientVersion: String? = null,
    )

    fun readPlaylistHtml(html: String): PlaylistPage? {
        val initialJson = extractInitialData(html) ?: return null
        val root = runCatching { json.parseToJsonElement(initialJson) as? JsonObject }.getOrNull() ?: return null
        val title = Text.clean(
            (root["metadata"] as? JsonObject)?.obj("playlistMetadataRenderer")?.text("title")
                ?: (root["header"] as? JsonObject)?.obj("playlistHeaderRenderer")?.obj("title")?.let(::runsText),
        )
        val items = ArrayList<ImportItem>()
        val seen = HashSet<String>()
        var continuation: String? = null
        walk(root) { o ->
            o.obj("playlistVideoRenderer")?.let { v ->
                parsePlaylistVideo(v, seen)?.let(items::add)
            }
            if (continuation == null) {
                o.obj("continuationItemRenderer")
                    ?.obj("continuationEndpoint")
                    ?.obj("continuationCommand")
                    ?.text("token")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { continuation = it }
            }
        }
        return PlaylistPage(
            title = title,
            items = items,
            continuation = continuation,
            apiKey = API_KEY.find(html)?.groupValues?.get(1),
            clientVersion = CLIENT_VERSION.find(html)?.groupValues?.get(1),
        )
    }

    fun readPlaylistContinuation(jsonText: String): PlaylistPage? {
        val root = runCatching { json.parseToJsonElement(jsonText) as? JsonObject }.getOrNull() ?: return null
        val items = ArrayList<ImportItem>()
        val seen = HashSet<String>()
        var continuation: String? = null
        walk(root) { o ->
            o.obj("playlistVideoRenderer")?.let { v ->
                parsePlaylistVideo(v, seen)?.let(items::add)
            }
            if (continuation == null) {
                o.obj("continuationItemRenderer")
                    ?.obj("continuationEndpoint")
                    ?.obj("continuationCommand")
                    ?.text("token")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { continuation = it }
            }
        }
        return PlaylistPage(title = null, items = items, continuation = continuation)
    }

    private fun parsePlaylistVideo(v: JsonObject, seen: MutableSet<String>): ImportItem? {
        val videoId = v.text("videoId")?.takeIf { ID.matches(it) } ?: return null
        if (!seen.add(videoId)) return null
        val rawTitle = Text.clean(v.obj("title")?.let(::runsText)) ?: return null
        if (rawTitle == "[Deleted video]" || rawTitle == "[Private video]") return null
        val artist = Text.clean(
            v.obj("shortBylineText")?.let(::runsText)
                ?: v.obj("longBylineText")?.let(::runsText),
        )?.removeSuffix(" - Topic")
        val ms = v.text("lengthSeconds")?.toLongOrNull()?.takeIf { it > 0 }?.times(1000)
            ?: v.obj("lengthText")?.let(::runsText)?.let(::parseDurationMs)
        return ImportItem(
            title = rawTitle,
            artists = listOfNotNull(artist?.takeIf { it.isNotBlank() }),
            durationMs = ms,
            youtubeId = videoId,
            reference = link(videoId),
        )
    }

    private fun parseDurationMs(text: String): Long? {
        val parts = text.trim().split(':').map { it.toLongOrNull() ?: return null }
        if (parts.size !in 2..3) return null
        return parts.fold(0L) { acc, n -> acc * 60 + n }.takeIf { it > 0 }?.times(1000)
    }

    internal fun extractInitialData(html: String): String? {
        val m = INITIAL_DATA_START.find(html) ?: return null
        val start = html.indexOf('{', m.range.first)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until html.length) {
            val c = html[i]
            when {
                escape -> escape = false
                inString -> when (c) {
                    '\\' -> escape = true
                    '"' -> inString = false
                }
                c == '"' -> inString = true
                c == '{' -> depth++
                c == '}' -> {
                    depth--
                    if (depth == 0) return html.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private val INITIAL_DATA_START = Regex("""(?:var\s+|window\[["']|window\.)?ytInitialData(?:["']\])?\s*=\s*\{""")

    private fun parseUri(text: String?): URI? {
        val s = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = runCatching { URI(s) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        return uri
    }

    private fun youtubeHost(uri: URI): String? {
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
        return host.takeIf { it == "youtu.be" || it == "youtube.com" || it == "music.youtube.com" || it == "youtube-nocookie.com" }
    }

    private fun query(raw: String?, key: String): String? = raw?.split('&')
        ?.map { it.substringBefore('=') to it.substringAfter('=', "") }
        ?.firstOrNull { it.first == key }
        ?.second

    private fun runsText(element: JsonObject): String? {
        (element["simpleText"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        val runs = element["runs"] as? JsonArray ?: return null
        return runs.mapNotNull { (it as? JsonObject)?.text("text") }.joinToString("").takeIf { it.isNotBlank() }
    }

    private fun walk(root: JsonElement, visit: (JsonObject) -> Unit) {
        when (root) {
            is JsonObject -> {
                visit(root)
                root.values.forEach { walk(it, visit) }
            }
            is JsonArray -> root.forEach { walk(it, visit) }
            else -> Unit
        }
    }

    private fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject
    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
}
