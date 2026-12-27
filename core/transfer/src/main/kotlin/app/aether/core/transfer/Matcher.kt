// After LastWave-Native's import matching (app/.../data/playlist/CsvPlaylistImporter.kt: matchRow,
// linkMatchesRow, queryVariants, verifiedSearch; GPL-3.0), held to PODIUM's rules for what's the same
// recording (sources/api matching, GPL-3.0; Tunify's ExactCopy keeps them too). Where LastWave's looser
// pass would take a studio "Song" for a "Song (Live)" it couldn't find, this takes nothing: the song is
// listed as not found rather than played wrong.
package app.aether.core.transfer

import app.aether.core.lyrics.matching.ArtistNames
import app.aether.core.lyrics.matching.Explicitness
import app.aether.core.lyrics.matching.TrackNormalizer
import app.aether.core.lyrics.matching.VersionTag
import app.aether.core.model.MediaKind
import app.aether.core.model.Track
import kotlin.math.abs

/**
 * Which song that plays here is the song a file or service describes. The same song is the same
 * words once packaging ("Remastered", "Official Audio", "From ...", "feat. ...") is set aside, the
 * same version of it (live, remix, acoustic, sped up: both ways, and by the same hands), by a
 * shared artist, of the same length give or take [LENGTH_TOLERANCE_MS] for songs (or
 * [VIDEO_LENGTH_TOLERANCE_MS] when only a music video upload exists) where both lengths are known,
 * and never a clean edition for an explicit one where the titles say so. A song named without an
 * artist must carry its title exactly. Nothing is taken for want of a better: no match, and the
 * song is listed as not found.
 */
object Matcher {
    /** Lengths further apart than this are two recordings, where both are known. */
    const val LENGTH_TOLERANCE_MS = 25_000L

    /** Music videos often carry a short visual intro or outro bumper compared to studio audio. */
    const val VIDEO_LENGTH_TOLERANCE_MS = 75_000L

    /** A song named by its title alone must be this close in length, where it's known. */
    const val TITLE_ONLY_TOLERANCE_MS = 10_000L

    private const val MAX_QUERIES = 5
    private const val MAX_FALLBACK_QUERIES = 6

    /**
     * What to search for, most precise first (LastWave's order): the title and the first artist, the
     * title and every artist, the title without its packaging and the first artist, the artists and the
     * title, the title, the title without its packaging.
     */
    fun queries(item: ImportItem): List<String> {
        val title = item.title.trim()
        if (title.isEmpty()) return emptyList()
        val artist = item.artists.joinToString(", ").trim()
        val primary = item.artists.firstOrNull()?.let { ArtistNames.split(it).firstOrNull() } ?: artist
        val base = TrackNormalizer.analyze(title, artist).baseTitle.trim().ifEmpty { title }
        return buildList {
            if (artist.isNotEmpty()) {
                add("$title $primary")
                if (artist != primary) add("$title $artist")
                if (base != title) add("$base $primary")
                add("$artist $title")
            }
            add(title)
            if (base != title) add(base)
        }.map(String::trim).filter(String::isNotEmpty).distinct().take(MAX_QUERIES)
    }

    /**
     * Extra search queries used only when [queries] find nothing: soundtrack-stripped titles (for
     * `- From "Movie"` tracks), split duo artists (`Vishal-Shekhar` -> `Vishal`), and secondary
     * credited artists (often the main vocalist after a composer credit).
     */
    fun fallbackQueries(item: ImportItem): List<String> {
        val title = item.title.trim()
        if (title.isEmpty()) return emptyList()
        val baseSet = queries(item).toSet()
        val artist = item.artists.joinToString(", ").trim()
        val clean = cleanForMatching(title).ifEmpty { title }
        val cleanBase = TrackNormalizer.analyze(clean, artist).baseTitle.trim().ifEmpty { clean }
        val directArtists = item.artists
            .flatMap { ArtistNames.split(it) }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val duoParts = item.artists
            .flatMap { credit -> if ('-' in credit) credit.split('-').map { it.trim() }.filter { it.length >= 4 } else emptyList() }
        val artistTokens = (directArtists + duoParts).distinct()
        val primary = artistTokens.firstOrNull().orEmpty()
        val feat = TrackNormalizer.analyze(title, artist).featuredArtists
        return buildList {
            if (cleanBase != title) {
                if (primary.isNotEmpty()) add("$cleanBase $primary")
                add(cleanBase)
            }
            for (extra in artistTokens.drop(1).take(4)) {
                add("$cleanBase $extra")
                if (clean != cleanBase) add("$clean $extra")
            }
            for (f in feat.take(2)) {
                add("$cleanBase $f")
            }
            if (cleanBase != clean && primary.isNotEmpty()) add("$clean $primary")
        }.map(String::trim).filter { it.isNotEmpty() && it !in baseSet }.distinct().take(MAX_FALLBACK_QUERIES)
    }

    /**
     * The ways to read [item]: as it was read, then, when that was a guess from one line of text
     * ("Stand by Me - Ben E. King" read as by "Stand by Me"), the line's other readings, the whole
     * line as a title last.
     */
    fun readings(item: ImportItem): List<ImportItem> {
        if (!item.loose) return listOf(item)
        val line = item.reference ?: return listOf(item.copy(loose = false))
        val others = Lines.readings(line).map { (title, artist) -> item.copy(title = title, artists = Lines.credits(artist), loose = false) }
        return (listOf(item.copy(loose = false)) + others).distinctBy { it.title to it.artists }
    }

    /**
     * Whether [track], the song a link in the file leads to, is the song the file names beside it. A
     * link is a claim, not proof: links go stale, and a stale one leads to some other video.
     */
    fun confirms(item: ImportItem, track: Track): Boolean {
        if (item.title.isBlank()) return true
        val eval = evaluate(item, track)
        val exactTitle = sameTitle(item.title, track.title)
        val titleOk = exactTitle || eval?.titleMatched == true ||
            sameSong(item.title, item.artists.joinToString(", "), track.title, track.artistLine) != null
        if (item.artists.isEmpty()) return titleOk
        return titleOk && (eval?.artistMatched == true || shareDirectArtist(item, track) || (exactTitle && track.artists.isEmpty()))
    }

    /** The song among [candidates] that is [item], the best of several, or null. */
    fun pick(item: ImportItem, candidates: List<Track>): Track? =
        candidates.withIndex()
            .mapNotNull { (idx, c) -> evaluate(item, c)?.let { idx to it } }
            .sortedWith(
                compareBy<Pair<Int, Match>> { (_, m) -> if (sameTitle(item.title, m.track.title)) 0 else 1 }
                    .thenBy { (_, m) -> if (m.track.kind == MediaKind.SONG) 0 else 1 }
                    .thenBy { (_, m) -> if (m.exactTags) 0 else 1 }
                    .thenBy { (_, m) -> if (m.directArtist) 0 else 1 }
                    .thenBy { (_, m) -> if (m.withinStandardLength) 0 else 1 }
                    .thenBy { (_, m) -> if (sameAlbum(item, m.track)) 0 else 1 }
                    .thenBy { (_, m) -> if (item.explicit != null && item.explicit != m.track.explicit) 1 else 0 }
                    .thenBy { (_, m) -> m.gap ?: Long.MAX_VALUE / 2 }
                    .thenBy { it.first },
            )
            .firstOrNull()?.second?.track

    /** Whether [candidate] is [item]: the rules above. */
    fun accepts(item: ImportItem, candidate: Track): Boolean = evaluate(item, candidate) != null

    private class Match(
        val track: Track,
        val titleMatched: Boolean,
        val artistMatched: Boolean,
        val exactTags: Boolean,
        val directArtist: Boolean,
        val withinStandardLength: Boolean,
        val gap: Long?,
    )

    private fun evaluate(item: ImportItem, candidate: Track): Match? {
        if (!candidate.available) return null
        if (item.title.isBlank()) return null
        if (candidate.kind == MediaKind.EPISODE) return null

        val wantArtistsLine = item.artists.joinToString(", ")
        val wantClean = cleanForMatching(item.title)

        // Title candidates derived from [candidate]: full cleaned title, before '|', and Artist/Title splits.
        val titleForms = titleFormsFor(candidate.title)
        var bestSong: SongCheck? = null
        var titleFormUsed = TitleForm(cleanForMatching(candidate.title), inferredArtists = emptyList())
        for (form in titleForms) {
            val check = sameSong(wantClean, wantArtistsLine, form.title, candidate.artistLine)
            if (check != null) {
                bestSong = check
                titleFormUsed = form
                break
            }
        }
        val song = bestSong ?: return null

        val gap = lengthGap(item, candidate)
        if (item.artists.isEmpty()) {
            // Known by its title alone: the title must match directly without pipe/dash rewrites, and length close.
            if (!sameTitle(item.title, candidate.title) && !sameTitle(wantClean, titleForms.first().title)) return null
            if (gap != null && gap > TITLE_ONLY_TOLERANCE_MS) return null
            return Match(candidate, true, true, song.exactTags, directArtist = true, withinStandardLength = true, gap = gap)
        }

        val direct = shareDirectArtist(item, candidate)
        val fromTitleOrPipes = if (direct) false else shareInferredArtist(item, candidate.title, titleFormUsed.inferredArtists)
        if (!direct && !fromTitleOrPipes) return null

        val isVideoFallback = candidate.kind != MediaKind.SONG || !song.exactTags || "|" in candidate.title
        val maxGap = if (isVideoFallback) VIDEO_LENGTH_TOLERANCE_MS else LENGTH_TOLERANCE_MS
        if (gap != null && gap > maxGap) return null

        return Match(
            track = candidate,
            titleMatched = true,
            artistMatched = true,
            exactTags = song.exactTags,
            directArtist = direct,
            withinStandardLength = gap == null || gap <= LENGTH_TOLERANCE_MS,
            gap = gap,
        )
    }

    private data class TitleForm(val title: String, val inferredArtists: List<String>)

    private fun titleFormsFor(rawTitle: String): List<TitleForm> = buildList {
        val fullClean = cleanForMatching(rawTitle)
        add(TitleForm(fullClean, emptyList()))
        if ('|' in rawTitle) {
            val pipeSegments = rawTitle.split('|').map { it.trim() }.filter { it.isNotEmpty() }
            val head = pipeSegments.firstOrNull().orEmpty()
            val headClean = cleanForMatching(head)
            val tail = pipeSegments.drop(1)
            if (headClean.isNotEmpty() && headClean != fullClean) {
                add(TitleForm(headClean, tail))
            }
            addSplitForms(head, tail)
        } else {
            addSplitForms(rawTitle, emptyList())
        }
    }

    private fun MutableList<TitleForm>.addSplitForms(segment: String, extraArtists: List<String>) {
        val m = ARTIST_TITLE_SPLIT.find(segment) ?: return
        val left = cleanForMatching(segment.substring(0, m.range.first))
        val right = cleanForMatching(segment.substring(m.range.last + 1))
        if (left.isNotEmpty() && right.isNotEmpty()) {
            // Most common YouTube video pattern: "Artist - Title" or "Artist : Title".
            add(TitleForm(right, listOf(segment.substring(0, m.range.first).trim()) + extraArtists))
            // Label pattern: "Title - Artist".
            add(TitleForm(left, listOf(segment.substring(m.range.last + 1).trim()) + extraArtists))
        }
    }

    private data class SongCheck(val exactTags: Boolean)

    /** The same words and the same version of them, explicit and clean kept apart where the titles say. */
    private fun sameSong(wantTitle: String, wantArtists: String, haveTitle: String, haveArtists: String): SongCheck? {
        val want = TrackNormalizer.analyze(wantTitle, wantArtists)
        val have = TrackNormalizer.analyze(haveTitle, haveArtists)
        val a = want.version
        val b = have.version
        if (a.identityKey.isEmpty() || b.identityKey.isEmpty()) return null
        val sameIdentity = a.identityKey == b.identityKey ||
            relaxContractions(a.identityKey) == relaxContractions(b.identityKey)
        if (!sameIdentity) return null
        val softTags = setOf(VersionTag.MUSIC_VIDEO_AUDIO, VersionTag.RADIO_EDIT, VersionTag.SINGLE_EDIT)
        val coreA = a.tags - softTags
        val coreB = b.tags - softTags
        if (coreA != coreB) return null
        if (coreA.any { it in STRICT_DETAIL_TAGS } && a.versionDetail != b.versionDetail) return null
        val wantHint = want.explicitnessHint ?: Explicitness.UNKNOWN
        val haveHint = have.explicitnessHint ?: Explicitness.UNKNOWN
        if (wantHint.conflictsWith(haveHint)) return null
        return SongCheck(exactTags = a.tags == b.tags)
    }

    private fun relaxContractions(key: String): String =
        CONTRACTED.replace(key) { m -> "${m.groupValues[1]}${m.groupValues[2]}" }

    private fun shareDirectArtist(item: ImportItem, candidate: Track): Boolean {
        val want = names(item.artists, TrackNormalizer.analyze(item.title).featuredArtists)
        val have = names(candidate.artists.map { channel(it.name) } + channel(candidate.artistLine), TrackNormalizer.analyze(candidate.title).featuredArtists)
        return want.isNotEmpty() && have.isNotEmpty() && (want intersect have).isNotEmpty()
    }

    private fun shareInferredArtist(item: ImportItem, rawTitle: String, inferredFromForm: List<String>): Boolean {
        val want = names(item.artists, TrackNormalizer.analyze(item.title).featuredArtists)
        if (want.isEmpty()) return false
        val pipeTail = if ('|' in rawTitle) rawTitle.split('|').drop(1) else emptyList()
        val extraCredits = (inferredFromForm + pipeTail)
            .flatMap { seg -> seg.split(',', '&', ';', '/').map { it.trim() } + seg }
            .filter { it.isNotBlank() }
        val have = names(extraCredits, TrackNormalizer.analyze(rawTitle).featuredArtists)
        if ((want intersect have).isNotEmpty()) return true
        // Last resort for YouTube label titles like "Kesariya Full Video Arijit Singh": whole-name word boundary hit for names >= 4 chars.
        val hay = " " + ArtistNames.normalize(rawTitle) + " "
        return want.any { w -> w.length >= 4 && " $w " in hay }
    }

    private fun names(credits: List<String>, featured: List<String>): Set<String> =
        (credits + featured)
            .filter { it.isNotBlank() }
            .flatMap { credit ->
                val expanded = listOf(credit) + splitDuoHyphen(credit)
                expanded.flatMap { form ->
                    val forms = ArtistNames.comparableForms(form)
                    forms + forms.mapNotNull(::collapseInitials)
                }
            }
            .toSet()

    /** Splits Indian composer duos like "Vishal-Shekhar" or "Sachin-Jigar" without splitting "Jay-Z" / "T-Pain". */
    private fun splitDuoHyphen(credit: String): List<String> {
        if ('-' !in credit) return emptyList()
        val parts = credit.split('-').map { it.trim() }
        if (parts.size < 2 || parts.any { it.length < 4 }) return emptyList()
        return parts + parts.joinToString(" & ")
    }

    /** Turns "a r rahman" into "ar rahman" and "m m keeravaani" into "mm keeravaani" so dotted initials match. */
    private fun collapseInitials(normalized: String): String? {
        if (!SINGLE_LETTER_RUN.containsMatchIn(normalized)) return null
        return SINGLE_LETTER_RUN.replace(normalized) { m -> m.value.replace(" ", "") }
    }

    /** A channel's name as the artist's ("Artist - Topic", "ArtistVEVO"). */
    private fun channel(name: String): String = name.removeSuffix(" - Topic").let { if (it.endsWith("VEVO") && it.length > 4) it.removeSuffix("VEVO") else it }

    /** Strips import-specific soundtrack attribution ("- From ...", "(From ...)") and video labels without touching VersionTag meanings like Live/Remix/Slowed. */
    internal fun cleanForMatching(raw: String): String {
        var s = raw
            .replace('’', '\'')
            .replace('‘', '\'')
            .replace('“', '"')
            .replace('”', '"')
            .replace('–', '-')
            .replace('—', '-')
        s = BRACKETED_SOUNDTRACK.replace(s, "")
        s = TRAILING_SOUNDTRACK.replace(s, "")
        s = VIDEO_LABEL.replace(s, "")
        s = EXTRA_VIDEO_LABEL.replace(s, "")
        s = UNBRACKETED_VIDEO_TAIL.replace(s, "")
        s = PART_NUM.replace(s) { m -> "Part ${m.groupValues[1]}" }
        s = VOL_NUM.replace(s) { m -> "Volume ${m.groupValues[1]}" }
        return s.replace(" & ", " and ").replace(SPACES, " ").trim()
    }

    /** The same title, word for word once case, signs and a video's own label ("Official Video") are set aside. */
    private fun sameTitle(a: String, b: String): Boolean {
        val x = Lines.normalize(cleanForMatching(a))
        val y = Lines.normalize(cleanForMatching(b))
        return x.isNotEmpty() && x == y
    }

    private fun sameAlbum(item: ImportItem, candidate: Track): Boolean {
        val a = item.album?.let { TrackNormalizer.analyze(it).version.identityKey }?.takeIf { it.isNotEmpty() } ?: return false
        val b = candidate.album?.title?.let { TrackNormalizer.analyze(it).version.identityKey }?.takeIf { it.isNotEmpty() } ?: return false
        return a == b
    }

    private fun lengthGap(item: ImportItem, candidate: Track): Long? {
        val a = item.durationMs ?: return null
        val b = candidate.durationMs ?: return null
        return abs(a - b)
    }

    /** A video's own label in brackets, never part of a song's name (LastWave's SAFE_VIDEO_LABEL_REGEX). */
    private val VIDEO_LABEL = Regex(
        """(?i)\s*[\[(](?:official\s+)?(?:music\s+video|lyric(?:al)?\s+video|audio\s+video|full\s+video|video\s+song|full\s+song|full\s+audio(?:\s+song)?|visualizer|visualiser|audio|video|track|hd|hq|4k)\b[^\])]*[\])]""",
    )
    private val EXTRA_VIDEO_LABEL = Regex(
        """(?i)\s*[\[(](?:lyrical|lyric|official\s+music|audio\s+only|video\s+only|mv|hd|hq|4k|uhd)\s*[\])]""",
    )
    private val BRACKETED_SOUNDTRACK = Regex(
        """(?i)\s*[\[(]\s*(?:from\s+["']?[^\]\)]+["']?|(?:original\s+(?:motion\s+picture\s+)?)?soundtrack(?:\s+(?:version|edition))?)\s*[\])]""",
    )
    private val TRAILING_SOUNDTRACK = Regex(
        """(?i)\s+-\s+(?:from\s+.+|(?:original\s+(?:motion\s+picture\s+)?)?soundtrack.*|title\s+track|original\s+score|bonus\s+track)$""",
    )
    private val UNBRACKETED_VIDEO_TAIL = Regex(
        """(?i)\s+(?:official\s+(?:music\s+|lyric(?:al)?\s+)?(?:video|audio)|full\s+(?:video\s+|audio\s+)?song|lyrical(?:\s+video)?|lyric\s+video|with\s+lyrics|audio\s+song|video\s+song)\s*$""",
    )
    private val ARTIST_TITLE_SPLIT = Regex("""(?:\s+(?:-|–|—|:)\s+|:\s+)""")
    private val CONTRACTED = Regex("""\b([\p{L}\p{N}]+)\s+(s|t|d|m|ll|ve|re|n)\b""")
    private val STRICT_DETAIL_TAGS = setOf(VersionTag.REMIX, VersionTag.RE_RECORDING, VersionTag.COVER, VersionTag.MASHUP, VersionTag.MEDLEY)
    private val SINGLE_LETTER_RUN = Regex("""\b[a-z](?:\s+[a-z])+\b""")
    private val PART_NUM = Regex("""(?i)\bpt\.?\s*(\d+)\b""")
    private val VOL_NUM = Regex("""(?i)\bvol\.?\s*(\d+)\b""")
    private val SPACES = Regex("""\s+""")
}
