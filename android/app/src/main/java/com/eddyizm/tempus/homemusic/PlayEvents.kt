package com.eddyizm.tempus.homemusic

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Listening data for the Hub's mixes and «Моя волна» (MIXES.md 3.2): the events of the app's player, kept on the
 * phone until the Hub has them. Plain JVM code, so the rules are unit-tested without Android; [HubPlays] wires
 * them to the player, the ♥ and the network.
 */

/** One `PlayEventIn` of `POST /api/plays/events`. */
class PlayEvent(
    @SerializedName("event_id") val eventId: String,
    val ts: String,
    val kind: String,
    val ref: String? = null,
    @SerializedName("nd_song_id") val ndSongId: String? = null,
    @SerializedName("position_s") val positionS: Double? = null,
    @SerializedName("duration_s") val durationS: Double? = null,
    val context: String? = null,
    val client: String,
    @SerializedName("target_type") val targetType: String? = null,
    @SerializedName("nd_album_id") val ndAlbumId: String? = null,
    @SerializedName("nd_artist_id") val ndArtistId: String? = null,
    @SerializedName("target_data") val targetData: Map<String, String>? = null,
    @SerializedName("reverts_event_id") val revertsEventId: String? = null,
    // Persisted locally, stripped by HubClient from HTTP bodies.
    @SerializedName("_compensation_chain") val compensationChain: Boolean = false,
    @SerializedName("_account") val account: String? = null,
    @SerializedName("playback_id") val playbackId: String? = null,
    @SerializedName("device_id") val deviceId: String? = null,
    @SerializedName("listened_ms") val listenedMs: Long? = null,
    @SerializedName("track_metadata") val trackMetadata: Map<String, Any>? = null,
    @SerializedName("_rejected") var rejected: String? = null,
    // Where the list came from (INSIGHTS.md 6.5); an old events file has neither.
    @SerializedName("launch_id") val launchId: String? = null,
    @SerializedName("launch_origin") val launchOrigin: String? = null,
) {
    // Missing target_type in persisted events is the original track contract.
    fun supported(typedFavorites: Boolean, compensationChains: Boolean = typedFavorites, checkpoints: Boolean = true): Boolean =
        ((kind != "progress" && kind != "interrupted" && kind != "error") || checkpoints) &&
            (!compensationChain || compensationChains) &&
            (typedFavorites || ((targetType == null || targetType == "track") && revertsEventId == null))

    companion object {
        const val START = "start"
        const val SKIP = "skip"
        const val FINISH = "finish"
        const val LIKE = "like"
        const val UNLIKE = "unlike"
        const val DISLIKE = "dislike"
        const val UNDISLIKE = "undislike"

        // java.time needs API 26; the app runs on 24
        fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        /** A track of the player: `hub:<ref>` is a catalog track ([HubTracks]), anything else a Navidrome song. */
        fun of(
            kind: String, mediaId: String, client: String, nowMs: Long,
            positionMs: Long? = null, durationMs: Long? = null, context: String? = null,
            playbackId: String? = null, deviceId: String? = null, listenedMs: Long? = null, account: String? = null,
            trackMetadata: Map<String, Any>? = null, launchId: String? = null, launchOrigin: String? = null,
        ): PlayEvent {
            val hub = mediaId.startsWith(HubTracks.ID_PREFIX)
            return PlayEvent(
                eventId = UUID.randomUUID().toString(),
                ts = iso(nowMs),
                kind = kind,
                ref = if (hub) mediaId.removePrefix(HubTracks.ID_PREFIX) else null,
                ndSongId = if (hub) null else mediaId,
                positionS = positionMs?.let { it.coerceAtLeast(0) / 1000.0 },
                durationS = durationMs?.takeIf { it > 0 }?.let { it / 1000.0 },
                context = context,
                client = client, playbackId = playbackId, deviceId = deviceId, listenedMs = listenedMs, account = account, trackMetadata = trackMetadata,
                launchId = launchId, launchOrigin = launchOrigin,
            )
        }

        fun favorite(
            type: String, id: String, starred: Boolean, eventId: String, revertsEventId: String?,
            client: String, nowMs: Long, context: String?, targetData: Map<String, String>? = null,
            compensationChain: Boolean = false,
            account: String? = null, launchId: String? = null, launchOrigin: String? = null,
        ): PlayEvent {
            val catalog = id.startsWith(HubTracks.ID_PREFIX)
            return PlayEvent(
                eventId, iso(nowMs), if (starred) LIKE else UNLIKE,
                ref = if (catalog) id.removePrefix(HubTracks.ID_PREFIX) else null,
                ndSongId = id.takeIf { !catalog && type == "track" },
                ndAlbumId = id.takeIf { !catalog && type == "album" },
                ndArtistId = id.takeIf { !catalog && type == "artist" },
                targetType = type, targetData = targetData, revertsEventId = revertsEventId,
                compensationChain = compensationChain,
                account = account,
                context = context, client = client, launchId = launchId, launchOrigin = launchOrigin,
            )
        }
    }
}

/**
 * Turns what the player does into `start` / `skip` / `finish` of one track at a time. `start` — sound began;
 * leaving the track is `finish` when it played to its end by itself or was left after ≥ 90 % of it, else `skip`.
 * Pause and seeking inside the track are no events, so the position is tracked between calls (an anchor plus
 * the time played since), for the moments the player only knows the next track's position.
 */
class PlayTracker(private val emit: (kind: String, track: Track, positionMs: Long?, nowMs: Long) -> Unit) {
    class Track(val mediaId: String, var durationMs: Long, val context: String?, val metadata: Map<String, Any>? = null, val launch: Launch? = null) {
        var playbackId: String = UUID.randomUUID().toString()
        var listenedMs: Long = 0
    }

    private var open: Track? = null
    private var anchorPosMs = 0L
    private var anchorAtMs = 0L
    private var playing = false

    val openId: String? get() = open?.mediaId

    /** Resume an existing attempt after a process restart, without emitting a second start. */
    fun restore(track: Track, playbackId: String, listenedMs: Long) {
        check(open == null)
        track.playbackId = playbackId
        track.listenedMs = listenedMs.coerceAtLeast(0)
        open = track
        playing = false
    }

    /** Sound is coming from [track] at [positionMs]: starts it, unless it is the one already open. */
    fun playing(track: Track, positionMs: Long, nowMs: Long) {
        val current = open
        if (current != null && current.mediaId != track.mediaId) leave(current.mediaId, null, nowMs, ended = false)
        if (open == null) {
            open = track
            emit(PlayEvent.START, track, positionMs, nowMs)
        } else if (track.durationMs > 0 && open!!.durationMs <= 0) {
            open!!.durationMs = track.durationMs
        }
        anchor(positionMs, nowMs, true)
    }

    /** Paused (or buffering) at [positionMs]. */
    fun paused(positionMs: Long, nowMs: Long) {
        if (open != null) anchor(positionMs, nowMs, false)
    }

    /** A seek inside the open track. */
    fun moved(positionMs: Long, nowMs: Long) {
        if (open != null) anchor(positionMs, nowMs, playing)
    }

    /**
     * The player left [mediaId] at [positionMs] (null: not known any more — estimated from the last anchor);
     * [ended]: it played to its end by itself. Nothing when that track was never started.
     */
    fun leave(mediaId: String?, positionMs: Long?, nowMs: Long, ended: Boolean, reason: String? = null) {
        val track = open ?: return
        val pos = if (positionMs != null && mediaId == track.mediaId) positionMs else position(nowMs)
        accumulate(nowMs)
        val duration = track.durationMs
        val finished = ended || (duration > 0 && pos >= duration * FINISH_SHARE)
        val at = if (ended && duration > 0) duration else pos
        open = null
        playing = false
        emit(reason ?: if (finished) PlayEvent.FINISH else PlayEvent.SKIP, track, at, nowMs)
    }

    /** Where the open track is now, by the last anchor. */
    fun position(nowMs: Long): Long {
        val played = if (playing) (nowMs - anchorAtMs).coerceAtLeast(0) else 0
        val pos = anchorPosMs + played
        val duration = open?.durationMs ?: 0
        return if (duration > 0) pos.coerceAtMost(duration) else pos
    }

    private fun accumulate(nowMs: Long) {
        if (playing) open?.let { it.listenedMs += (nowMs - anchorAtMs).coerceAtLeast(0) }
        anchorAtMs = nowMs
    }

    fun checkpoint(nowMs: Long) {
        val track = open ?: return
        val pos = position(nowMs)
        accumulate(nowMs)
        anchorPosMs = pos
        emit("progress", track, pos, nowMs)
    }

    private fun anchor(positionMs: Long, nowMs: Long, isPlaying: Boolean) {
        accumulate(nowMs)
        anchorPosMs = positionMs.coerceAtLeast(0)
        anchorAtMs = nowMs
        playing = isPlaying
    }

    companion object {
        const val FINISH_SHARE = 0.9
    }
}

/** Pending outbox events as the sync center shows them: ♥, 👎 and listens (everything else counts as a listen). */
data class PlayEventCounts(val likes: Int, val dislikes: Int, val listens: Int) {
    val total: Int get() = likes + dislikes + listens
}

/**
 * The events not yet taken by the Hub, oldest first, in a JSON file: they outlive the process and offline days.
 * Pending events remain until the Hub acknowledges them.
 */
class PlayEventStore(private val file: File) {
    private val gson = Gson()
    private var events: MutableList<PlayEvent>? = null

    @Synchronized
    fun add(event: PlayEvent) {
        val list = load().toMutableList()
        if (list.any { it.eventId == event.eventId }) return
        if (event.kind == "progress" && event.playbackId != null && event.deviceId != null && event.listenedMs != null) {
            list.removeAll { old -> old.kind == "progress" && old.playbackId == event.playbackId &&
                old.deviceId == event.deviceId && old.account == event.account && old.ts.take(15) == event.ts.take(15) &&
                old.listenedMs != null && old.listenedMs <= event.listenedMs }
        }
        if (event.kind == PlayEvent.DISLIKE || event.kind == PlayEvent.UNDISLIKE) {
            // the newest mark of a track is the one that counts: an unsent earlier mark of it is dropped
            val target = event.ref ?: event.ndSongId
            if (target != null) list.removeAll { old ->
                (old.kind == PlayEvent.DISLIKE || old.kind == PlayEvent.UNDISLIKE) && old.rejected == null &&
                    old.account == event.account && (old.ref ?: old.ndSongId) == target
            }
        }
        list += event
        save(list)
        events = list
    }

    @Synchronized
    fun head(n: Int): List<PlayEvent> = load().take(n)

    @Synchronized
    fun compatibleHead(n: Int, typedFavorites: Boolean, compensationChains: Boolean = typedFavorites,
                       account: String? = null, checkpoints: Boolean = true): List<PlayEvent> =
        load().asSequence().filter { it.rejected == null && it.supported(typedFavorites, compensationChains, checkpoints) && (it.account == null || it.account == account) }.take(n).toList()

    @Synchronized
    fun size(): Int = load().size

    /** Events still waiting for the Hub; quarantined ones are not counted. */
    @Synchronized
    fun pendingCount(): Int = pendingCounts().total

    /** Pending events split into ♥, 👎 and listens; quarantined ones are not counted. */
    @Synchronized
    fun pendingCounts(): PlayEventCounts {
        var likes = 0
        var dislikes = 0
        var listens = 0
        for (event in load()) {
            if (event.rejected != null) continue
            when (event.kind) {
                PlayEvent.LIKE, PlayEvent.UNLIKE -> likes++
                PlayEvent.DISLIKE, PlayEvent.UNDISLIKE -> dislikes++
                else -> listens++
            }
        }
        return PlayEventCounts(likes, dislikes, listens)
    }

    /** Events the Hub refused; they stay in the file but are never sent again. */
    @Synchronized
    fun quarantinedCount(): Int = load().count { it.rejected != null }

    @Synchronized
    fun remove(sent: Collection<PlayEvent>) {
        val ids = sent.mapTo(HashSet()) { it.eventId }
        val list = load().toMutableList()
        if (list.removeAll { it.eventId in ids }) {
            save(list)
            events = list
        }
    }

    @Synchronized
    fun quarantine(reasons: Map<String, String>) {
        val list = load()
        val changed = list.filter { reasons.containsKey(it.eventId) }
        val previous = changed.map { it.rejected }
        changed.forEach { it.rejected = reasons[it.eventId] }
        try { save(list) } catch (e: Exception) {
            changed.forEachIndexed { index, event -> event.rejected = previous[index] }
            throw e
        }
    }

    private fun load(): MutableList<PlayEvent> {
        events?.let { return it }
        val backup = File(file.path + ".bak")
        if (!file.exists() && backup.exists()) check(backup.renameTo(file))
        val loaded = if (!file.exists()) mutableListOf() else {
            val parsed: List<PlayEvent>? = gson.fromJson(file.readText(), object : TypeToken<List<PlayEvent>>() {}.type)
            requireNotNull(parsed) { "Listening outbox is not a JSON array" }
            parsed.toMutableList()
        }
        events = loaded
        return loaded
    }

    private fun save(list: List<PlayEvent>) =
        writeAtomically(file, gson.toJson(list), "Could not replace listening outbox")

}

/**
 * One «Не нравится» mark: its target id(s) and when the mark was created. A Hub row can name a track by both its
 * catalog `ref` (`hub:<ref>`) and its Navidrome song id; the ids stay together so either player representation
 * matches and an undo removes all of them.
 */
data class DislikeMark(val targets: Set<String>, val createdAt: Long = 0L) {
    constructor(id: String, createdAt: Long = 0L) : this(setOf(id), createdAt)

    /** The first target id, for callers that keep a single id per mark. */
    val id: String get() = targets.firstOrNull().orEmpty()
}

/** Merges marks by target id; a target present on both sides keeps the newest [DislikeMark.createdAt]. */
internal fun mergeDislikeMarks(local: Collection<DislikeMark>, incoming: Collection<DislikeMark>): List<DislikeMark> {
    val result = mutableListOf<DislikeMark>()
    for (mark in local) addDislikeMark(result, mark)
    for (mark in incoming) addDislikeMark(result, mark)
    return result
}

private fun addDislikeMark(marks: MutableList<DislikeMark>, mark: DislikeMark) {
    if (mark.targets.isEmpty()) return
    val overlapping = marks.filter { old -> old.targets.any(mark.targets::contains) }
    val targets = LinkedHashSet<String>()
    overlapping.forEach { targets.addAll(it.targets) }
    targets.addAll(mark.targets)
    val createdAt = maxOf(mark.createdAt, overlapping.maxOfOrNull { it.createdAt } ?: Long.MIN_VALUE)
    marks.removeAll(overlapping.toSet())
    marks.add(DislikeMark(targets, createdAt))
}

/** ISO 8601 (with or without a zone/fraction) to UTC milliseconds; the Hub stores its times as naive UTC. */
internal fun parseHubTime(value: String?): Long {
    if (value.isNullOrBlank()) return 0L
    val text = value.trim()
    text.toLongOrNull()?.let { return it }
    val match = Regex(
        """^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$"""
    ).matchEntire(text) ?: return 0L
    val fraction = match.groupValues[7].let { if (it.isEmpty()) 0 else it.padEnd(3, '0').take(3).toInt() }
    val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        isLenient = false
        clear()
        set(
            match.groupValues[1].toInt(), match.groupValues[2].toInt() - 1, match.groupValues[3].toInt(),
            match.groupValues[4].toInt(), match.groupValues[5].toInt(), match.groupValues[6].toInt(),
        )
        set(Calendar.MILLISECOND, fraction)
    }
    val millis = try { cal.timeInMillis } catch (_: Exception) { return 0L }
    val zone = match.groupValues[8]
    if (zone.isEmpty() || zone == "Z") return millis
    val sign = if (zone[0] == '-') -1 else 1
    val digits = zone.substring(1).replace(":", "")
    val offset = (digits.substring(0, 2).toInt() * 60 + digits.substring(2, 4).toInt()) * 60_000L
    return millis - sign * offset
}

/**
 * The 👎 marks themselves, in a file of their own: a mark outlives the delivery of its event to the Hub and a
 * restart of the app. The outbox ([PlayEventStore]) only carries the change to the Hub, so a flush never clears a
 * mark; both files hold the same ids while the event waits.
 */
class DislikeMarkStore(private val file: File) {
    private val gson = Gson()
    private var marks: MutableList<DislikeMark>? = null

    @Synchronized
    fun all(): Set<String> = load().flatMapTo(HashSet()) { it.targets }

    @Synchronized
    fun entries(): List<DislikeMark> = load().toList()

    @Synchronized
    fun createdAt(id: String): Long? = load().firstOrNull { id in it.targets }?.createdAt

    /** Marks or unmarks [id]; the file is written before this returns, so a restart keeps the mark. */
    @Synchronized
    fun set(id: String, disliked: Boolean, createdAt: Long = System.currentTimeMillis()) {
        val current = load()
        val existing = current.filter { id in it.targets }
        val updated = current.filterNot { id in it.targets }.toMutableList()
        if (disliked) {
            val targets = LinkedHashSet<String>().apply {
                existing.forEach { addAll(it.targets) }
                add(id)
            }
            val at = maxOf(createdAt, existing.maxOfOrNull { it.createdAt } ?: Long.MIN_VALUE)
            updated.add(DislikeMark(targets, at))
        }
        if (updated.toSet() != current.toSet()) {
            marks = updated
            save(updated)
        }
    }

    /** Merges [incoming] by target id (newest created_at wins); returns whether the stored marks changed. */
    @Synchronized
    fun merge(incoming: Collection<DislikeMark>): Boolean {
        val current = load()
        val merged = mergeDislikeMarks(current, incoming)
        if (merged.toSet() == current.toSet()) return false
        marks = merged.toMutableList()
        save(merged)
        return true
    }

    @Synchronized
    fun clear() {
        val current = load()
        marks = mutableListOf()
        if (current.isNotEmpty()) save(emptyList())
    }

    private fun load(): MutableList<DislikeMark> {
        marks?.let { return it }
        val backup = File(file.path + ".bak")
        if (!file.exists() && backup.exists()) check(backup.renameTo(file))
        val loaded = if (!file.exists()) mutableListOf() else parseMarks(file.readText())
        marks = loaded
        return loaded
    }

    private fun parseMarks(text: String): MutableList<DislikeMark> {
        val array = JsonParser.parseString(text).asJsonArray
        val loaded = mutableListOf<DislikeMark>()
        for (element in array) {
            if (element.isJsonPrimitive) {
                val id = element.asString
                if (id.isNotEmpty()) loaded.add(DislikeMark(id))
                continue
            }
            val obj = element.asJsonObject
            val targets = LinkedHashSet<String>()
            obj.getAsJsonArray("targets")?.forEach { item ->
                item.asString.takeIf { it.isNotEmpty() }?.let(targets::add)
            }
            (obj.get("id") ?: obj.get("target"))?.takeIf { it.isJsonPrimitive }?.asString
                ?.takeIf { it.isNotEmpty() }?.let(targets::add)
            if (targets.isEmpty()) continue
            val at = obj.get("created_at")?.let { value ->
                if (value.isJsonPrimitive && value.asJsonPrimitive.isNumber) value.asLong
                else parseHubTime(if (value.isJsonPrimitive) value.asString else null)
            } ?: 0L
            loaded.add(DislikeMark(targets, at))
        }
        return loaded
    }

    private fun save(marks: List<DislikeMark>) =
        writeAtomically(file, gson.toJson(marks.map { StoredMark(it.targets.toList(), it.createdAt) }),
            "Could not replace dislike marks")

    private data class StoredMark(val targets: List<String>, @SerializedName("created_at") val createdAt: Long)
}

/** Writes [text] to [file] through fsync and rename, so a crash leaves either the old or the new content. */
internal fun writeAtomically(file: File, text: String, failure: String) {
    file.parentFile?.let { check(it.exists() || it.mkdirs()) }
    val tmp = File(file.path + ".tmp")
    tmp.outputStream().use { out ->
        out.write(text.toByteArray(Charsets.UTF_8))
        out.fd.sync()
    }
    if (tmp.renameTo(file)) return
    val backup = File(file.path + ".bak")
    if (backup.exists()) check(backup.delete())
    val hadFile = file.exists()
    if (hadFile) check(file.renameTo(backup))
    if (!tmp.renameTo(file)) {
        if (hadFile) check(backup.renameTo(file))
        throw java.io.IOException(failure)
    }
    if (hadFile) check(backup.delete())
}

/** Keeps events in memory until both the outbox and the open-attempt snapshot have been written. */
class DurableEventWriter(private val write: (PlayEvent) -> Unit) {
    private val pending = ArrayDeque<PlayEvent>()

    fun enqueue(event: PlayEvent) { pending.addLast(event) }

    fun drain(): Boolean {
        while (pending.isNotEmpty()) {
            try { write(pending.first()) } catch (_: Exception) { return false }
            pending.removeFirst()
        }
        return true
    }
}

/**
 * Sends the stored events in batches of up to [batch] (the Hub takes ≤ 500). Rejected individual events remain
 * quarantined with a reason. A batch refused as a
 * whole stays for the next try, later each time it fails. A Hub without the
 * endpoint (404, older than the mixes) is asked again only rarely.
 */
class PlaySender(
    private val store: PlayEventStore,
    private val send: (List<PlayEvent>) -> Outcome,
    private val batch: Int = 500,
    private val typedFavorites: () -> Boolean = { true },
    private val compensationChains: () -> Boolean = typedFavorites,
    private val account: () -> String? = { null },
    private val checkpoints: () -> Boolean = { true },
    private val maxBatchesPerFlush: Int = MAX_BATCHES_PER_FLUSH,
) {
    enum class Outcome { SENT, PARTIAL, REFUSED, TOO_LARGE, RETRY, NO_ENDPOINT }

    private var failures = 0

    /**
     * Sends what there is, at most [maxBatchesPerFlush] batches a pass, so a long offline backlog goes out in
     * pauses; returns the delay before the next try, or null when nothing is left.
     */
    @Synchronized
    fun flush(): Long? {
        val typed = typedFavorites()
        val chains = compensationChains()
        val checkpointSupport = checkpoints()
        var batchSize = batch
        var sent = 0
        while (true) {
            val events = store.compatibleHead(batchSize, typed, chains, account(), checkpointSupport)
            if (events.isEmpty()) {
                failures = 0
                return if (store.size() > 0) CAPABILITY_RETRY_MS else null
            }
            if (sent == maxBatchesPerFlush) return PACE_MS
            sent++
            when (send(events)) {
                Outcome.SENT -> {
                    failures = 0
                    store.remove(events)
                }
                Outcome.PARTIAL -> failures = 0
                Outcome.TOO_LARGE -> {
                    if (events.size <= 1) {
                        store.quarantine(mapOf(events.single().eventId to "Server rejected single event as too large (413)"))
                    } else batchSize = (events.size / 2).coerceAtLeast(1)
                }
                // Split, so one event the Hub cannot take does not hold back every event behind it.
                Outcome.REFUSED -> {
                    if (events.size <= 1) {
                        store.quarantine(mapOf(events.single().eventId to "Hub refused the event (400)"))
                    } else batchSize = (events.size / 2).coerceAtLeast(1)
                }
                Outcome.RETRY -> return retryDelay(++failures)
                Outcome.NO_ENDPOINT -> {
                    failures++
                    return NO_ENDPOINT_DELAY_MS
                }
            }
        }
    }

    /** Failed batches since the last accepted one (read-only; the sync center). */
    @Synchronized
    fun consecutiveFailures(): Int = failures

    /** The server is back and stable: the next try is not held back by an earlier failure. */
    @Synchronized
    fun resetBackoff() {
        failures = 0
    }

    companion object {
        const val FIRST_RETRY_MS = 30_000L
        const val MAX_RETRY_MS = 30 * 60_000L
        const val NO_ENDPOINT_DELAY_MS = 6 * 60 * 60_000L
        const val CAPABILITY_RETRY_MS = 5 * 60_000L
        const val MAX_BATCHES_PER_FLUSH = 4
        const val PACE_MS = 2_000L

        fun retryDelay(failures: Int): Long =
            (FIRST_RETRY_MS shl (failures - 1).coerceIn(0, 10)).coerceAtMost(MAX_RETRY_MS)
    }
}
