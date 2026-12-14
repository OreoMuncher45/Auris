package com.music.bitchord.data.unreleased

import com.music.bitchord.data.Http
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One artist in the directory of unreleased trackers.
 *
 * The trackers themselves are public Google Sheets, and the directory is the
 * list of them: which artist has a tracker, which sheet it is, and whether
 * that tracker is still being kept up. Nothing here is audio — a tracker is a
 * sheet of titles, dates, notes and links to files hosted elsewhere.
 */
data class UnreleasedArtist(
    /** The artist's name as the directory writes it. */
    val name: String,
    /** The tracker's id: a sheet id, or a domain for the trackers that are one. */
    val trackerId: String,
    /** Whether the tracker's links are known to work. */
    val linksWork: Boolean,
    /** Whether the tracker has been updated lately. */
    val updated: Boolean,
    /** Whether this is the artist's main tracker rather than an alternative one. */
    val best: Boolean,
)

/**
 * The directory of artists with an unreleased tracker.
 *
 * The list is one CSV, a few dozen kilobytes, served with a year's cache
 * header — so it is fetched once and then answered from the HTTP cache. The
 * trackers behind it are far too big to fetch in bulk (the largest is tens of
 * thousands of rows), so they are read one artist and one tab at a time.
 *
 * The names are the artist's own, which is what makes this matchable: a
 * YouTube Music artist page says "Playboi Carti", and so does this.
 */
object UnreleasedDirectory {

    /** The live directory. */
    const val CSV_URL = "https://artists.artistgrid.cx/artists.csv"

    /** Where the artists' photographs are, as WebP. */
    const val ASSET_BASE = "https://assets.artistgrid.cx/webp"

    private val client by lazy {
        HttpClient(OkHttp) {
            // The one client every request in the app goes through, so the
            // offline switch and the disk cache apply here too.
            engine { preconfigured = Http.client }
            expectSuccess = true
            install(HttpTimeout) {
                requestTimeoutMillis = 45_000
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 40_000
            }
        }
    }

    /**
     * The directory, fetched at most once an hour.
     *
     * The cache is the HTTP one: the file is served with a year's freshness,
     * so a second read inside an hour costs nothing but a cache lookup.
     * On top of that the parsed rows are kept for as long as the app runs:
     * the search matches names against them on every keystroke, and a
     * directory that is re-read for each of them would spend its time
     * fetching rather than answering.
     */
    @Volatile private var parsed: List<UnreleasedArtist>? = null

    suspend fun artists(): Result<List<UnreleasedArtist>> {
        parsed?.let { return Result.success(it) }
        return runCatching {
            val body = client.get(CSV_URL).bodyAsText()
            // The parse is a few hundred rows of CSV; it is not worth the
            // main thread, and this is called from the UI's own coroutine.
            val rows = withContext(Dispatchers.Default) { parseArtistsCsv(body) }
            // An empty answer is not kept: it is a fault, not a directory
            // with no artists in it, and keeping it would make the fault
            // permanent for as long as the app ran.
            if (rows.isNotEmpty()) parsed = rows
            rows
        }
    }

    /**
     * The artists whose name matches [query], best first.
     *
     * A name matches when it is the same, when it starts with the query, or
     * when it contains it — "kanye" finds "Kanye West", "drake" finds "Drake"
     * and "Drake & Josh" alike, and the directory's own order decides between
     * them. An empty query matches nothing: an empty search field is not a
     * request for all six hundred artists.
     */
    fun search(artists: List<UnreleasedArtist>, query: String): List<UnreleasedArtist> {
        val wanted = normalize(query)
        if (wanted.isEmpty()) return emptyList()
        return artists.mapNotNull { artist ->
            val name = normalize(artist.name)
            val rank = when {
                name == wanted -> 0
                name.startsWith(wanted) -> 1
                wanted.startsWith(name) -> 2
                name.contains(wanted) -> 3
                else -> null
            }
            rank?.let { it to artist }
        }
            // The main tracker first among equals: an artist's alternative
            // trackers are the same songs in other sheets, and the main one
            // is the one that is kept up.
            .sortedWith(compareBy({ it.first }, { !it.second.best }, { it.second.name }))
            .map { it.second }
    }

    /**
     * The artist whose tracker is [name]'s, or null when there is none.
     *
     * This is the artist page's question: YouTube Music says "Playboi Carti",
     * and the directory has to say whether that artist has a tracker at all.
     */
    fun match(artists: List<UnreleasedArtist>, name: String): UnreleasedArtist? =
        search(artists, name).firstOrNull()

    /**
     * The artist's name reduced to what a match can be made on.
     *
     * Letters and digits only, and whatever was in brackets is dropped: the
     * directory writes "Pusha T [Alt #3]" and "Kanye West (yetracker.net)"
     * where the world writes "Pusha T" and "Kanye West", and a page that
     * names the artist plainly must still find them.
     */
    fun normalize(name: String): String =
        name.replace(Regex("""[(\[{][^)\]}]*[)\]}]"""), " ")
            .lowercase()
            .filter { it.isLetterOrDigit() }

    /** The artist's photograph, when the directory has one. */
    fun imageUrl(artist: UnreleasedArtist): String = imageUrlFor(artist.name)

    /**
     * The artist's photograph, by name.
     *
     * The directory's portraits are named after the artist, so a track played
     * from a tracker can carry one even when the sheet gave the row no cover
     * of its own — which is most rows, and leaves the player and the saved
     * catalogue with something to draw.
     */
    fun imageUrlFor(name: String): String =
        "$ASSET_BASE/${name.lowercase().filter { it.isLetterOrDigit() }}.webp"

    /**
     * The artist's name as a person writes it, without the tracker notes the
     * directory hangs off it.
     *
     * The directory disambiguates alternative trackers as "Pusha T [Alt #3]"
     * and "Kanye West (yetracker.net)". A track played from one of those
     * trackers belongs to "Pusha T" and "Kanye West" in the player, not to a
     * sheet's filename.
     */
    fun displayName(name: String): String =
        name.replace(Regex("""[(\[{][^)\]}]*[)\]}]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    /**
     * The directory's rows, parsed.
     *
     * The file is CSV with a header: name, the tracker id, who keeps it,
     * whether the links work, whether it is being updated, and whether it is
     * the main tracker. The credit column is free text with commas and
     * quotes in it, so the rows are read properly rather than split on a
     * comma.
     */
    internal fun parseArtistsCsv(csv: String): List<UnreleasedArtist> {
        val rows = splitCsvRows(csv)
        val header = rows.firstOrNull()?.map { it.trim().lowercase() } ?: return emptyList()
        val nameAt = header.indexOf("name")
        val idAt = header.indexOf("url")
        if (nameAt < 0 || idAt < 0) return emptyList()
        fun cell(row: List<String>, index: Int): String =
            row.getOrNull(index)?.trim().orEmpty()
        return rows.drop(1).mapNotNull { row ->
            val name = cell(row, nameAt)
            val trackerId = cell(row, idAt)
            if (name.isEmpty() || trackerId.isEmpty()) return@mapNotNull null
            UnreleasedArtist(
                name = name,
                trackerId = trackerId,
                linksWork = cell(row, header.indexOf("links_work")) == "1",
                updated = cell(row, header.indexOf("updated")) == "1",
                best = cell(row, header.indexOf("best")).equals("true", ignoreCase = true),
            )
        }
    }

    /**
     * CSV rows, one list of cells each.
     *
     * A cell may be quoted, and a quoted cell may hold commas, newlines and
     * doubled quotes — the credits column does all three. Splitting on the
     * comma alone would tear those rows apart.
     */
    internal fun splitCsvRows(csv: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var index = 0
        while (index < csv.length) {
            val char = csv[index]
            when {
                quoted && char == '"' && index + 1 < csv.length && csv[index + 1] == '"' -> {
                    cell.append('"')
                    index++
                }
                char == '"' -> quoted = !quoted
                !quoted && char == ',' -> {
                    row.add(cell.toString())
                    cell.setLength(0)
                }
                !quoted && (char == '\n' || char == '\r') -> {
                    // A \r\n pair is one line ending, not two.
                    if (char == '\r' && index + 1 < csv.length && csv[index + 1] == '\n') index++
                    row.add(cell.toString())
                    cell.setLength(0)
                    if (row.any { it.isNotBlank() }) rows.add(row)
                    row = mutableListOf()
                }
                else -> cell.append(char)
            }
            index++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row.add(cell.toString())
            if (row.any { it.isNotBlank() }) rows.add(row)
        }
        return rows
    }
}
