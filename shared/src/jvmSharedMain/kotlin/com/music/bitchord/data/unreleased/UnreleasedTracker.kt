package com.music.bitchord.data.unreleased

import com.music.bitchord.data.Http
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One tab of a tracker: a sheet of rows, under a name of its own. */
data class UnreleasedTab(
    /** The tab's slug, as the tracker names it ("main", "released", "stems"). */
    val slug: String,
    /** The sheet id of the tab's rows. */
    val gid: String,
    /** How many rows the tab holds. */
    val count: Int,
)

/** What a tracker is, before any of its rows are read. */
data class UnreleasedTrackerMeta(
    /** The tracker's own name ("Playboi Carti Tracker [MAIN]"). */
    val name: String,
    /** When the tracker was last changed, as the API states it. */
    val lastUpdated: String?,
    /** Its tabs, the biggest first. */
    val tabs: List<UnreleasedTab>,
) {
    /**
     * The tab the unreleased rows are in.
     *
     * Trackers name it differently — "main", "Unreleased", "Main Sheet" —
     * but the slug is nearly always "main", and the rest of the names are
     * decorations around that word. A tracker without one falls back to its
     * biggest tab, which is where the unreleased rows are when there is no
     * better answer.
     */
    val unreleasedTab: UnreleasedTab?
        get() = tabs.firstOrNull { it.slug == "main" }
            ?: tabs.firstOrNull { it.slug.contains("unreleased", true) }
            ?: tabs.firstOrNull { it.slug.contains("leak", true) }
            ?: tabs.maxByOrNull { it.count }
}

/** One row of a tracker: a track that has not been released. */
data class UnreleasedTrack(
    /** The track's title, without the credits that follow it on the sheet. */
    val title: String,
    /** The bracketed lines under the title: features, producers, notes. */
    val credits: List<String>,
    /** Whatever the sheet says about the track. */
    val notes: String?,
    /** The runtime, as the sheet writes it ("3:54", "N/A", "?:??"). */
    val length: String?,
    /** When it leaked, as the sheet writes it ("Apr 2, 2011"). */
    val leakDate: String?,
    /** The sheet's own kind ("Lost", "Leak", ...). */
    val type: String?,
    /** How much of it is out ("Full", "Snippet", "Confirmed"). */
    val availableLength: String?,
    /** The sheet's quality note ("High Quality", "Not Available"). */
    val quality: String?,
    /** Where the file is. The tracker hosts nothing itself. */
    val links: List<String>,
    /** The era or album the track is filed under. */
    val era: String?,
    /** The era's artwork, when the sheet has one. */
    val eraCover: String?,
)

/** One page of a tab. */
data class UnreleasedTabPage(
    /** The tracker's name. */
    val trackerName: String,
    /** The tab's own name, as the tracker writes it. */
    val tabName: String,
    /** The rows on this page. */
    val tracks: List<UnreleasedTrack>,
    /**
     * The names the tracker gives its tabs, by slug.
     *
     * The metadata says which tabs there are and how many rows each holds,
     * but not what they are called; the rows' own answer carries the names
     * ("Unreleased", "Stems"), which are worth showing rather than the
     * slugs they are keyed by.
     */
    val tabNames: Map<String, String> = emptyMap(),
)

/**
 * The tracker API.
 *
 * A tracker is a Google Sheet with a fixed layout, and this API reads one and
 * hands it over as JSON: the tabs it has, and the rows of one tab at a time.
 *
 * The rows are read a page at a time. The largest tracker holds more than ten
 * thousand rows and answers in megabytes, which is no more a thing to put on
 * a phone's screen than a whole album is — but fifty rows is a screenful, and
 * the API will serve exactly that many.
 */
object UnreleasedTracker {

    /** The live API. */
    const val API = "https://trackerapi.artistgrid.cx"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client by lazy {
        HttpClient(OkHttp) {
            engine { preconfigured = Http.client }
            expectSuccess = true
            install(HttpTimeout) {
                // A big tracker takes the API a while to parse: the biggest
                // one measured ten seconds for fifty rows. The default
                // read timeout is shorter than that.
                requestTimeoutMillis = 60_000
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 50_000
            }
        }
    }

    /** The tracker's tabs, without any of its rows. */
    suspend fun meta(trackerId: String): Result<UnreleasedTrackerMeta> = runCatching {
        val body = client.get("$API/sh/$trackerId/meta").bodyAsText()
        withContext(Dispatchers.Default) { parseMeta(body) }
    }

    /**
     * A page of one tab's rows.
     *
     * @param limit how many rows to read; the API serves as many as asked for.
     * @param offset how many rows to skip, for the page after this one.
     */
    suspend fun tab(
        trackerId: String,
        gid: String,
        limit: Int = 50,
        offset: Int = 0,
    ): Result<UnreleasedTabPage> = runCatching {
        val body = client.get("$API/sh/$trackerId/gid/$gid") {
            parameter("limit", limit.coerceIn(1, 200))
            parameter("offset", offset.coerceAtLeast(0))
        }.bodyAsText()
        withContext(Dispatchers.Default) { parseTab(body) }
    }

    /**
     * A whole tab, for searching rather than scrolling.
     *
     * The ordinary page is fifty rows because that is a screenful. A search
     * is the one question that has to look at every row: the track somebody
     * typed may sit ten thousand rows into a sheet, and answering "nothing"
     * after the first page would be a lie. The API will serve the tab in one
     * answer, and the parsed rows are kept for the next keystroke so the
     * search does not fetch them again.
     *
     * Kept to one tab at a time: a tracker's rows are tens of megabytes
     * parsed, and holding several would cost more memory than the rest of the
     * app's screens together.
     */
    suspend fun allTracks(trackerId: String, gid: String): Result<List<UnreleasedTrack>> {
        val key = "$trackerId|$gid"
        wholeTab?.takeIf { it.first == key }?.let { return Result.success(it.second) }
        return runCatching {
            // The tracker's front page is the whole main tab, and the API
            // serves it from cache in about a second — a tenth of the time
            // the same rows take when asked for by gid. It is only the main
            // tab, so its own `tab.gid` decides whether it answers this
            // question or the gid request below has to.
            val fast = client.get("$API/sh/$trackerId/").bodyAsText()
            val (fastGid, fastTracks) = withContext(Dispatchers.Default) {
                val root = json.parseToJsonElement(fast)
                val id = ((root as? JsonObject)?.get("tab") as? JsonObject)?.string("gid")
                id to parseTab(root).tracks
            }
            val tracks = if (fastGid == null || fastGid == gid) {
                fastTracks
            } else {
                val body = client.get("$API/sh/$trackerId/gid/$gid") {
                    parameter("limit", WHOLE_TAB_LIMIT)
                    parameter("offset", 0)
                }.bodyAsText()
                withContext(Dispatchers.Default) { parseTab(body).tracks }
            }
            if (tracks.isNotEmpty()) wholeTab = key to tracks
            tracks
        }
    }

    /** The one whole tab already read, by tracker and tab. */
    @Volatile
    private var wholeTab: Pair<String, List<UnreleasedTrack>>? = null

    /**
     * How many rows one whole-tab read asks for. Larger than any tracker the
     * directory currently lists; the API serves the rows it has.
     */
    private const val WHOLE_TAB_LIMIT = 50_000

    /** The API's answer to [body]: the tracker's tabs. */
    internal fun parseMeta(body: String): UnreleasedTrackerMeta {
        val root = json.parseToJsonElement(body) as? JsonObject ?: JsonObject(emptyMap())
        val tabs = (root["tabs"] as? JsonObject)?.entries.orEmpty().mapNotNull { (slug, value) ->
            val tab = value as? JsonObject ?: return@mapNotNull null
            val gid = tab.string("gid") ?: return@mapNotNull null
            UnreleasedTab(
                slug = slug,
                gid = gid,
                count = tab.int("count") ?: 0,
            )
        }
        return UnreleasedTrackerMeta(
            name = root.string("name").orEmpty(),
            lastUpdated = root.string("lastUpdated"),
            // The biggest tab first: it is the one the unreleased rows are
            // in, and the order the tabs are offered in.
            tabs = tabs.sortedByDescending { it.count },
        )
    }

    /** The API's answer to [body]: one tab's rows. */
    internal fun parseTab(body: String): UnreleasedTabPage =
        parseTab(json.parseToJsonElement(body))

    /** The API's answer to an already-parsed body: one tab's rows. */
    internal fun parseTab(root: JsonElement): UnreleasedTabPage {
        val page = root as? JsonObject ?: JsonObject(emptyMap())
        val trackerName = page.string("name").orEmpty()
        val tabName = (page["tab"] as? JsonObject)?.string("name").orEmpty()
        val tracks = mutableListOf<UnreleasedTrack>()
        // The usual shape: eras, each with its own rows.
        (page["eras"] as? JsonArray).orEmpty().forEach { eraElement ->
            val era = eraElement as? JsonObject ?: return@forEach
            val eraName = era.string("name")
            val eraCover = era.string("cover_art")
            (era["tracks"] as? JsonArray).orEmpty().forEach { trackElement ->
                val track = trackElement as? JsonObject ?: return@forEach
                track.toUnreleasedTrack(eraName, eraCover)?.let { tracks.add(it) }
            }
        }
        // The other shape: the rows are flat, each carrying its own era.
        if (tracks.isEmpty()) {
            (page["tracks"] as? JsonArray).orEmpty().forEach { trackElement ->
                val track = trackElement as? JsonObject ?: return@forEach
                val eraName = track.string("era")
                val eraCover = track.string("era_cover_art")
                track.toUnreleasedTrack(eraName, eraCover)?.let { tracks.add(it) }
            }
        }
        // The answer lists every tab of the tracker with the name it is
        // known by, which the metadata alone does not say.
        val tabNames = (page["tabs"] as? JsonArray).orEmpty().mapNotNull { element ->
            val tab = element as? JsonObject ?: return@mapNotNull null
            val slug = tab.string("slug") ?: return@mapNotNull null
            val name = tab.string("name") ?: return@mapNotNull null
            slug to name
        }.toMap()
        return UnreleasedTabPage(trackerName, tabName, tracks, tabNames)
    }

    /** One row of a tab, as the app holds it. */
    private fun JsonObject.toUnreleasedTrack(era: String?, eraCover: String?): UnreleasedTrack? {
        // The title is a name of its own: a title, the credits under it, and
        // the raw sheet cell they came from.
        val name = this["name"]
        val nameObject = name as? JsonObject
        val title = (nameObject?.string("title") ?: (name as? JsonPrimitive)?.contentOrNull)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val credits = (nameObject?.get("credits") as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val links = (this["links"] as? JsonArray).orEmpty().mapNotNull { link ->
            val url = (link as? JsonObject)?.string("url")
            url?.takeIf { it.startsWith("http") }
        }
        return UnreleasedTrack(
            title = title,
            credits = credits,
            notes = string("notes"),
            length = string("track_length"),
            leakDate = string("leak_date"),
            type = string("type"),
            availableLength = string("available_length"),
            quality = string("quality"),
            links = links,
            era = era,
            eraCover = eraCover,
        )
    }

    /** A string field, or null when it is absent or not a string. */
    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** A number field, or null when it is absent or not a number. */
    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()
}
