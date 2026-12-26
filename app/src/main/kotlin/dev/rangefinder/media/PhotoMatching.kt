package dev.rangefinder.media

import dev.rangefinder.camera.MediaKind
import kotlin.math.abs
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What file names say about where a photo is from. */
internal object CameraFileNames {
    /**
     * What an X100V calls its files unless told otherwise: DSCF0001.JPG, or _DSF0001.JPG in Adobe RGB.
     * Shows photos as the camera's before it was ever connected. Other Fujifilm cameras do the same, so theirs
     * are shown too; and the camera's menu can change the letters, in which case photos from other apps only show
     * up once the camera was connected and they were matched ([ImportHistory.seen]).
     */
    private val default = Regex("""(DSCF|_DSF)\d{4}( \(\d+\))?\.(jpe?g|raf|hif|heif|heic|mov|mp4|avi)""", RegexOption.IGNORE_CASE)

    /** Any name a camera can give: four characters and four digits, by the DCF standard all cameras follow. */
    private val possible = Regex("""[a-z0-9_]{4}\d{4}( \(\d+\))?\.[^.]+""", RegexOption.IGNORE_CASE)

    private val duplicateSuffix = Regex(""" \(\d+\)(?=\.[^.]+$)""")

    /** [possible], as far as SQL's LIKE can say it. An underscore stands for any one character. */
    val sqlPatterns = listOf("________.%", "________ (%")

    fun isDefault(name: String) = default.matches(name)
    fun isPossible(name: String) = possible.matches(name)

    /** MediaStore saves a second DSCF0001.JPG as "DSCF0001 (1).JPG". Lower case. */
    fun original(name: String) = (if (" (" in name) name.replace(duplicateSuffix, "") else name).lowercase()
}

/**
 * Whether two readings of one photo's capture time can be of the same moment.
 *
 * The camera sends its wall clock without a time zone, and [dev.rangefinder.camera.MediaInfo.capturedAtMillis] is
 * that clock read in the phone's present zone, to the second. MediaStore's DATE_TAKEN comes from the same clock
 * in the EXIF block, with fractions of a second. If the EXIF block has no zone either, Android's scanner guesses one
 * (ModernMediaScanner.parseOptionalDateTaken): whatever multiple of 15 minutes, up to 24 hours, brings the time
 * closest to that of the location fix or to when the file was written. So for a photo copied the next evening it
 * is a day off. That guess is relative to UTC and ours to the phone's zone, which adds up to 14 hours more.
 *
 * Hence: apart by a multiple of 15 minutes, give or take two seconds, and by 38 hours at most. All real zones are such
 * multiples. Another photo of the same name would have to be taken within those days, after the numbers began again, and
 * then still meet this by a chance of 1 in 180.
 */
internal fun isSameMoment(one: Long, other: Long): Boolean {
    val apart = abs(one - other)
    val rest = apart % ZONE_STEP
    return apart <= MOST_APART + TOLERANCE && minOf(rest, ZONE_STEP - rest) <= TOLERANCE
}

private val ZONE_STEP = 15.minutes.inWholeMilliseconds
private val TOLERANCE = 2.seconds.inWholeMilliseconds
private val MOST_APART = (24 + 14).hours.inWholeMilliseconds

/**
 * The photos on the phone, by what a file on the camera can be recognised by. Built once per change of MediaStore.
 *
 * @param unread ids of photos whose date is still to be read from the file itself.
 */
class PhoneIndex(val items: List<ImportedItem>, internal val unread: Set<Long> = emptySet()) {
    private val byId = items.associateBy { it.id }
    private val byName = items.groupBy { CameraFileNames.original(it.fileName) }

    internal operator fun get(id: Long): ImportedItem? = byId[id]

    /**
     * A file of the same name from the same moment. The size does not matter: other apps may have fetched a reduced
     * copy. Only if one of the times is missing does the exact size take their place. Never by name alone,
     * as the camera's numbers begin again after 9999 and on a new card.
     *
     * Of several, the one this app imported, then the largest.
     */
    internal fun match(file: CameraFile): ImportedItem? {
        val taken = file.info.capturedAtMillis
        return named(file).filter {
            if (taken != null && it.takenAtMillis != null) isSameMoment(taken, it.takenAtMillis)
            else file.info.sizeBytes != null && file.info.sizeBytes == it.sizeBytes
        }.minWithOrNull(compareBy({ !it.isOurs }, { -it.sizeBytes }))
    }

    /** A photo of this name is here, and which one it is will be known within moments. */
    internal fun isUndecided(file: CameraFile) = unread.isNotEmpty() && named(file).any { it.id in unread }

    internal fun named(file: CameraFile): List<ImportedItem> = byName[CameraFileNames.original(file.info.fileName)].orEmpty()
}

/** Answers "is this camera file on the phone?" for one state of the phone's photos and the ledger. */
class ImportedIndex(private val phone: PhoneIndex, private val history: ImportHistory) {
    constructor(items: List<ImportedItem>, history: ImportHistory) : this(PhoneIndex(items), history)

    /** The phone's copy, whichever app brought it, or null. Also recognises files the ledger does not know. */
    fun find(file: CameraFile): ImportedItem? =
        known(file, history.imported) ?: known(file, history.seen) ?: phone.match(file)

    /** Ids are given out anew when the media database is rebuilt, so the name has to be right as well. */
    private fun known(file: CameraFile, ids: Map<MediaKey, Long>): ImportedItem? =
        ids[file.key]?.let(phone::get)
            ?.takeIf { CameraFileNames.original(it.fileName) == CameraFileNames.original(file.info.fileName) }

    /**
     * Never on this phone and worth trying. A photo deleted from the phone does not come back as new. One that may
     * turn out to be here is not new yet, or it would be imported again.
     */
    fun isNew(file: CameraFile): Boolean =
        file.info.kind != MediaKind.Other &&
            file.key !in history.imported && file.key !in history.seen && file.key !in history.refused &&
            find(file) == null && !phone.isUndecided(file)

    /** What the ledger does not know yet about photos that other apps brought here. */
    internal fun unrecorded(files: List<CameraFile>): Map<MediaKey, Long> = buildMap {
        for (file in files) {
            val copy = find(file) ?: continue
            if (!copy.isOurs && history.seen[file.key] != copy.id) put(file.key, copy.id)
        }
    }

    /** For the log: how the rule for matching does on real photos. */
    internal fun describeMatches(files: List<CameraFile>): String {
        val copies = files.map(::find)
        val elsewhere = copies.count { it != null && !it.isOurs }
        val missed = files.filterIndexed { index, file -> copies[index] == null && phone.named(file).isNotEmpty() }
        val example = missed.firstOrNull()?.let { file ->
            val apart = phone.named(file).mapNotNull { copy ->
                copy.takenAtMillis?.let { theirs -> file.info.capturedAtMillis?.let { abs(it - theirs) / 1000 } }
            }.minOrNull()
            ", for example ${file.info.fileName}, " + if (apart == null) "without a time" else "$apart s apart"
        }.orEmpty()
        return "Of ${files.size} camera files ${copies.count { it != null }} are on this phone, $elsewhere of them outside our album. " +
            "${missed.size} more share only their name with a photo here$example"
    }
}

/**
 * What "On this phone" lists of all the photos in [items]: this app's album, everything that was ever recognised
 * as a file on the camera, and what has the camera's kind of name.
 */
internal fun fromCamera(items: List<ImportedItem>, history: ImportHistory): List<ImportedItem> {
    val seen = history.seen.entries.associate { (key, id) -> id to CameraFileNames.original(key.fileName) }
    return items.filter {
        it.isOurs || CameraFileNames.isDefault(it.fileName) || seen[it.id] == CameraFileNames.original(it.fileName)
    }
}
