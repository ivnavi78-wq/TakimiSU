package eu.kanade.tachiyomi.ui.manga

import kotlin.math.abs
import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** Raw donor metadata is retained so future matching rules can re-evaluate it. */
@Serializable
data class BridgeReadRecord(
    val donorMangaId: Long,
    val donorSourceId: Long,
    val donorUrl: String,
    val chapterId: Long,
    val chapterUrl: String,
    val chapterName: String,
    val chapterNumber: Double,
)

@Serializable
data class ChapterBridgeLink(
    val primaryMangaId: Long,
    val bridgeMangaId: Long,
    val bridgeSourceId: Long,
    val bridgeSourceName: String,
    val bridgeUrl: String,
    val maxBridgedChapter: Double,
    val maxReadBridgedChapter: Double = -1.0,
    val readChapterNumbers: List<Double> = emptyList(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val readRecords: List<BridgeReadRecord> = emptyList(),
    val pendingPortableReads: List<PortableBridgeRead> = emptyList(),
) {
    fun isChapterReadViaBridge(chapterNumber: Double): Boolean {
        if (chapterNumber < 0.0) return false
        if (readChapterNumbers.isNotEmpty()) {
            return readChapterNumbers.any { abs(it - chapterNumber) < 0.001 }
        }
        // Legacy maximum is a cursor, not evidence that every earlier chapter was read.
        return false
    }
}

data class BridgeChapterCandidate(
    val chapterId: Long,
    val chapterNumber: Double,
    val isRead: Boolean,
)

data class BridgeReconcileResult(
    val chapterIdsToMarkRead: List<Long>,
    val bridgeCompleted: Boolean,
)

object TakimiChapterBridgeStore {
    private const val FILE_NAME = "takimisu_chapter_bridge.json"
    private const val EPS = 0.001

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    // primaryMangaId -> ChapterBridgeLink
    private val _linksByPrimary = MutableStateFlow<Map<Long, ChapterBridgeLink>>(emptyMap())
    val linksByPrimary: StateFlow<Map<Long, ChapterBridgeLink>> = _linksByPrimary.asStateFlow()

    // Быстрый обратный индекс: bridgeMangaId -> primaryMangaId
    @Volatile
    private var primaryByBridge: Map<Long, Long> = emptyMap()

    fun init(context: Context) {
        synchronized(lock) {
            if (storageFile == null) {
                storageFile = File(context.applicationContext.filesDir, FILE_NAME)
            }
            if (!loaded) {
                loadFromDiskLocked()
            }
        }
    }

    /**
     * Если читалка открыта на теневом тайтле моста — возвращает ID основного тайтла,
     * чтобы подхватить его GPU-пресет сканов и скорость автоскролла.
     */
    fun resolvePrimaryMangaId(mangaId: Long): Long {
        if (mangaId <= 0L) return mangaId
        return primaryByBridge[mangaId] ?: mangaId
    }

    fun isBridgeManga(mangaId: Long): Boolean = mangaId > 0L && primaryByBridge.containsKey(mangaId)

    fun getLinkForPrimary(primaryMangaId: Long): ChapterBridgeLink? = _linksByPrimary.value[primaryMangaId]

    fun getLinkForBridge(bridgeMangaId: Long): ChapterBridgeLink? {
        val primaryId = primaryByBridge[bridgeMangaId] ?: return null
        return _linksByPrimary.value[primaryId]
    }

    /**
     * Регистрирует или обновляет мост перед открытием глав с источника-донора.
     */
    fun registerBridge(
        primaryMangaId: Long,
        bridgeMangaId: Long,
        bridgeSourceId: Long,
        bridgeSourceName: String,
        bridgeUrl: String,
        initialReadChapter: Double,
        initialActuallyReadChapter: Double = -1.0,
        initialReadNumbers: List<Double> = emptyList(),
        initialPortableReads: List<PortableBridgeRead> = emptyList(),
        expectedExisting: ChapterBridgeLink? = null,
    ): Boolean {
        if (primaryMangaId <= 0L || bridgeMangaId <= 0L || primaryMangaId == bridgeMangaId) return false
        synchronized(lock) {
            if (!loaded || bridgeUrl.isBlank()) return false
            val links = _linksByPrimary.value
            if (primaryByBridge.containsKey(primaryMangaId) || links.containsKey(bridgeMangaId)) return false
            if (primaryByBridge[bridgeMangaId]?.let { it != primaryMangaId } == true) return false
            val existing = links[primaryMangaId]
            if (expectedExisting != null && existing != expectedExisting) return false
            if (existing?.bridgeMangaId == bridgeMangaId &&
                (existing.bridgeSourceId != bridgeSourceId || existing.bridgeUrl != bridgeUrl)
            ) return false
            val mergedNumbers = buildList {
                existing?.readChapterNumbers?.forEach { add(it) }
                initialReadNumbers.filter { it.isFinite() && it >= 0.0 }.forEach { num ->
                    if (none { abs(it - num) < EPS }) add(num)
                }
            }.sorted()
            val maxFromNums = mergedNumbers.maxOrNull() ?: -1.0
            val keptCursor = maxOf(existing?.maxBridgedChapter ?: -1.0, initialReadChapter.takeIf { it.isFinite() } ?: -1.0, maxFromNums)
            val keptActualRead = maxOf(existing?.maxReadBridgedChapter ?: -1.0, initialActuallyReadChapter.takeIf { it.isFinite() } ?: -1.0, maxFromNums)
            val link = ChapterBridgeLink(
                primaryMangaId = primaryMangaId,
                bridgeMangaId = bridgeMangaId,
                bridgeSourceId = bridgeSourceId,
                bridgeSourceName = bridgeSourceName,
                bridgeUrl = bridgeUrl,
                maxBridgedChapter = keptCursor,
                maxReadBridgedChapter = keptActualRead,
                readChapterNumbers = mergedNumbers,
                readRecords = existing?.readRecords.orEmpty(),
                pendingPortableReads = (existing?.pendingPortableReads.orEmpty() + initialPortableReads).distinct(),
                updatedAtMillis = System.currentTimeMillis(),
            )
            return updateStateLocked(_linksByPrimary.value + (primaryMangaId to link))
        }
    }

    /**
     * Вызывается из ReaderViewModel, когда глава реально помечена прочитанной.
     * Записывает точный номер прочитанной главы в readChapterNumbers и продвигает курсор.
     */
    fun onBridgeChapterRead(bridgeMangaId: Long, chapterNumber: Double) =
        recordBridgeRead(bridgeMangaId, chapterNumber, null)

    fun onBridgeChapterRead(chapter: tachiyomi.domain.chapter.model.Chapter) {
        if (!chapter.read || chapter.id <= 0L || chapter.url.isBlank()) return
        recordBridgeRead(chapter.mangaId, chapter.chapterNumber, chapter)
    }

    private fun recordBridgeRead(
        bridgeMangaId: Long,
        chapterNumber: Double,
        chapter: tachiyomi.domain.chapter.model.Chapter?,
    ) {
        if (bridgeMangaId <= 0L || !chapterNumber.isFinite() || chapterNumber < 0.0) return
        synchronized(lock) {
            val primaryId = primaryByBridge[bridgeMangaId] ?: return
            val link = _linksByPrimary.value[primaryId] ?: return
            if (link.bridgeMangaId != bridgeMangaId) return
            val record = chapter?.let {
                BridgeReadRecord(
                    donorMangaId = bridgeMangaId,
                    donorSourceId = link.bridgeSourceId,
                    donorUrl = link.bridgeUrl,
                    chapterId = it.id,
                    chapterUrl = it.url,
                    chapterName = it.name,
                    chapterNumber = chapterNumber,
                )
            }
            val records = if (record == null || record in link.readRecords) link.readRecords else link.readRecords + record
            val alreadyTracked = link.readChapterNumbers.any { abs(it - chapterNumber) < EPS }
            val nextNumbers = if (alreadyTracked) {
                link.readChapterNumbers
            } else {
                (link.readChapterNumbers + chapterNumber).sorted()
            }
            val nextRead = maxOf(link.maxReadBridgedChapter, chapterNumber)
            val nextCursor = maxOf(link.maxBridgedChapter, chapterNumber)
            if (records == link.readRecords && alreadyTracked && nextRead <= link.maxReadBridgedChapter + EPS && nextCursor <= link.maxBridgedChapter + EPS) {
                return
            }

            val updated = link.copy(
                maxBridgedChapter = nextCursor,
                maxReadBridgedChapter = nextRead,
                readChapterNumbers = nextNumbers,
                readRecords = records,
                updatedAtMillis = System.currentTimeMillis(),
            )
            updateStateLocked(_linksByPrimary.value + (primaryId to updated))
        }
    }

    /**
     * Вызывается после обновления глав основного тайтла:
     * 1) Отмечает прочитанными ТОЛЬКО точные главы из readChapterNumbers (без закрашивания 1..N-1).
     * 2) Закрывает мост только когда все прочитанные через мост главы появились на основном источнике
     *    и основной источник догнал курсор.
     */
    fun reconcilePrimaryChapters(
        primaryMangaId: Long,
        primaryChapters: List<BridgeChapterCandidate>,
    ): BridgeReconcileResult {
        synchronized(lock) {
            val link = _linksByPrimary.value[primaryMangaId]
                ?: return BridgeReconcileResult(emptyList(), bridgeCompleted = false)

            // Numeric-only historical records cannot prove identity across seasons or parts.
            // Preserve them until the coordinator can verify the original donor.
            return BridgeReconcileResult(emptyList(), bridgeCompleted = false)
        }
    }

    /**
     * Подбирает стартовую главу на доноре (первая глава строго выше текущего максимума).
     */
    fun pickNextBridgeChapterId(
        bridgeChapters: List<BridgeChapterCandidate>,
        afterChapterNumber: Double,
    ): Long? {
        return bridgeChapters
            .asSequence()
            .filter { it.chapterNumber > afterChapterNumber + EPS }
            .sortedBy { it.chapterNumber }
            .firstOrNull()
            ?.chapterId
    }

    /**
     * Recover only explicit legacy read numbers with a unique, currently read donor row.
     * A legacy cursor alone is never evidence. Keep unresolved numbers untouched.
     */
    fun recoverLegacyReads(
        expected: ChapterBridgeLink,
        donor: tachiyomi.domain.manga.model.Manga,
        chapters: List<tachiyomi.domain.chapter.model.Chapter>,
    ): ChapterBridgeLink = synchronized(lock) {
        val current = _linksByPrimary.value[expected.primaryMangaId] ?: return@synchronized expected
        if (current != expected || donor.id != current.bridgeMangaId ||
            donor.source != current.bridgeSourceId || donor.url != current.bridgeUrl
        ) return@synchronized current
        // Existing records from another donor make the origin of old numeric entries uncertain.
        if (current.readRecords.any {
                it.donorMangaId != donor.id || it.donorSourceId != donor.source || it.donorUrl != donor.url
            }) return@synchronized current
        val recovered = current.readChapterNumbers.mapNotNull { number ->
            if (current.pendingPortableReads.any { it.chapterNumber == number }) return@mapNotNull null
            if (!number.isFinite() || number < 0.0 ||
                current.readRecords.any { it.chapterNumber == number }
            ) return@mapNotNull null
            val ch = chapters.filter {
                it.mangaId == donor.id && it.chapterNumber.isFinite() &&
                    abs(it.chapterNumber - number) < EPS
            }.singleOrNull() ?: return@mapNotNull null
            if (!ch.read || ch.id <= 0L || ch.url.isBlank() || ch.chapterNumber != number) return@mapNotNull null
            val key = tachiyomi.domain.chapter.service.ChapterIdentity.identify(ch.name, ch.chapterNumber)
            // Old records lack season/volume/part provenance; do not infer it.
            if (key.kind != tachiyomi.domain.chapter.service.ChapterIdentity.Kind.WHOLE ||
                key.season != null || key.volume != null
            ) return@mapNotNull null
            BridgeReadRecord(donor.id, donor.source, donor.url, ch.id, ch.url, ch.name, ch.chapterNumber)
        }
        if (recovered.isEmpty()) return@synchronized current
        val updated = current.copy(readRecords = (current.readRecords + recovered).distinct(),
            updatedAtMillis = System.currentTimeMillis())
        if (updateStateLocked(_linksByPrimary.value + (current.primaryMangaId to updated))) updated else current
    }

    /** Resolve portable identities only against actual local donor rows, never foreign DB IDs. */
    fun resolvePortableReads(
        expected: ChapterBridgeLink,
        donor: tachiyomi.domain.manga.model.Manga,
        chapters: List<tachiyomi.domain.chapter.model.Chapter>,
    ): ChapterBridgeLink = synchronized(lock) {
        val current = _linksByPrimary.value[expected.primaryMangaId] ?: return@synchronized expected
        if (current != expected) return@synchronized current
        val resolved = current.pendingPortableReads.mapNotNull { portable ->
            if (portable.donorSourceId != donor.source || portable.donorUrl != donor.url) return@mapNotNull null
            val ch = chapters.singleOrNull {
                it.mangaId == donor.id && it.url == portable.chapterUrl &&
                    it.name == portable.chapterName && it.chapterNumber == portable.chapterNumber
            } ?: return@mapNotNull null
            if (!ch.read || ch.id <= 0L || ch.url.isBlank() || !ch.chapterNumber.isFinite()) return@mapNotNull null
            portable to BridgeReadRecord(donor.id, donor.source, donor.url, ch.id, ch.url, ch.name, ch.chapterNumber)
        }
        if (resolved.isEmpty()) return@synchronized current
        val updated = current.copy(
            readRecords = (current.readRecords + resolved.map { it.second }).distinct(),
            pendingPortableReads = current.pendingPortableReads - resolved.map { it.first }.toSet(),
            updatedAtMillis = System.currentTimeMillis(),
        )
        if (updateStateLocked(_linksByPrimary.value + (current.primaryMangaId to updated))) updated else current
    }

    /** Compare-and-remove: do not close a bridge that changed during reconciliation. */
    fun completeVerifiedBridge(expected: ChapterBridgeLink): Boolean = synchronized(lock) {
        if (_linksByPrimary.value[expected.primaryMangaId] != expected || expected.pendingPortableReads.isNotEmpty()) return@synchronized false
        updateStateLocked(_linksByPrimary.value - expected.primaryMangaId)
    }

    fun removeBridge(primaryMangaId: Long) {
        synchronized(lock) {
            if (!_linksByPrimary.value.containsKey(primaryMangaId)) return
            updateStateLocked(_linksByPrimary.value - primaryMangaId)
        }
    }

    /** A donor may become the primary only when every recorded read survives in its local rows. */
    fun canRetireIntoDonor(
        expected: ChapterBridgeLink,
        donor: tachiyomi.domain.manga.model.Manga,
        chapters: List<tachiyomi.domain.chapter.model.Chapter>,
    ): Boolean = synchronized(lock) {
        if (!loaded || _linksByPrimary.value[expected.primaryMangaId] != expected ||
            donor.id != expected.bridgeMangaId || donor.source != expected.bridgeSourceId ||
            donor.url != expected.bridgeUrl || _linksByPrimary.value.containsKey(donor.id) ||
            _linksByPrimary.value.values.count { it.bridgeMangaId == donor.id } != 1 ||
            expected.pendingPortableReads.isNotEmpty() || chapters.isEmpty()
        ) return@synchronized false
        val byId = chapters.associateBy { it.id }
        if (expected.readChapterNumbers.any { number ->
                expected.readRecords.none { it.chapterNumber == number }
            }) return@synchronized false
        if (expected.maxReadBridgedChapter >= 0.0 &&
            expected.readRecords.none { it.chapterNumber >= expected.maxReadBridgedChapter }
        ) return@synchronized false
        expected.readRecords.all { record ->
            val ch = byId[record.chapterId]
            record.donorMangaId == donor.id && record.donorSourceId == donor.source &&
                record.donorUrl == donor.url && ch != null && ch.mangaId == donor.id &&
                ch.read && ch.url == record.chapterUrl && ch.name == record.chapterName &&
                ch.chapterNumber == record.chapterNumber
        }
    }

    fun retireIntoDonor(
        expected: ChapterBridgeLink,
        donor: tachiyomi.domain.manga.model.Manga,
        chapters: List<tachiyomi.domain.chapter.model.Chapter>,
    ): Boolean = synchronized(lock) {
        if (!donor.favorite || !canRetireIntoDonor(expected, donor, chapters)) return@synchronized false
        updateStateLocked(_linksByPrimary.value - expected.primaryMangaId)
    }

    /** The reverse index has one owner per donor; never duplicate or overwrite a live link. */
    fun canMigratePrimary(fromId: Long, toId: Long, replace: Boolean): Boolean = synchronized(lock) {
        if (!loaded || fromId <= 0L || toId <= 0L || fromId == toId) return@synchronized false
        val link = _linksByPrimary.value[fromId] ?: return@synchronized true
        if (!replace) return@synchronized true // Copy the manga, not ownership of its donor.
        if (_linksByPrimary.value.containsKey(toId)) return@synchronized false
        if (link.bridgeMangaId == toId) return@synchronized false // Requires explicit verified retirement.
        if (primaryByBridge.containsKey(toId)) return@synchronized false
        true
    }

    fun migratePrimaryMangaId(fromId: Long, toId: Long, replace: Boolean): Boolean {
        synchronized(lock) {
            if (!canMigratePrimary(fromId, toId, replace)) return false
            val link = _linksByPrimary.value[fromId] ?: return true
            if (!replace) return true
            val map = _linksByPrimary.value.toMutableMap()
            map.remove(fromId)
            map[toId] = link.copy(primaryMangaId = toId)
            return updateStateLocked(map)
        }
    }

    /** Restore only the journaled donor; retain any reads recorded after the move. */
    fun restoreInterruptedMigration(snapshot: ChapterBridgeLink, destinationId: Long): Boolean = synchronized(lock) {
        if (!loaded || snapshot.primaryMangaId <= 0L || destinationId <= 0L ||
            snapshot.primaryMangaId == destinationId || snapshot.primaryMangaId == snapshot.bridgeMangaId
        ) return@synchronized false
        val links = _linksByPrimary.value
        val original = links[snapshot.primaryMangaId]
        val destination = links[destinationId]
        fun sameDonor(link: ChapterBridgeLink) =
            link.bridgeMangaId == snapshot.bridgeMangaId &&
                link.bridgeSourceId == snapshot.bridgeSourceId && link.bridgeUrl == snapshot.bridgeUrl
        if (original != null && !sameDonor(original)) return@synchronized false
        if (links.values.any {
                it.bridgeMangaId == snapshot.bridgeMangaId &&
                    it.primaryMangaId != snapshot.primaryMangaId && it.primaryMangaId != destinationId
            }) return@synchronized false
        val moved = destination?.takeIf(::sameDonor)
        if (original != null && moved != null) return@synchronized false
        if (original == null && moved == null && destination != null && destinationId != snapshot.bridgeMangaId) {
            return@synchronized false
        }
        val latest = original ?: moved ?: snapshot
        val restored = latest.copy(
            primaryMangaId = snapshot.primaryMangaId,
            maxBridgedChapter = maxOf(snapshot.maxBridgedChapter, latest.maxBridgedChapter),
            maxReadBridgedChapter = maxOf(snapshot.maxReadBridgedChapter, latest.maxReadBridgedChapter),
            readChapterNumbers = (snapshot.readChapterNumbers + latest.readChapterNumbers).distinct().sorted(),
            readRecords = (snapshot.readRecords + latest.readRecords).distinct(),
            pendingPortableReads = (snapshot.pendingPortableReads + latest.pendingPortableReads).distinct(),
            updatedAtMillis = System.currentTimeMillis(),
        )
        val next = links.toMutableMap()
        if (moved != null) next.remove(destinationId)
        next[snapshot.primaryMangaId] = restored
        updateStateLocked(next)
    }

    fun exportLinks(): List<ChapterBridgeLink> = _linksByPrimary.value.values.toList()

    fun importLinks(links: List<ChapterBridgeLink>): Boolean {
        if (links.isEmpty()) return true
        synchronized(lock) {
            if (!loaded || links.map { it.primaryMangaId }.distinct().size != links.size) return false
            val merged = _linksByPrimary.value.toMutableMap()
            for (link in links) {
                if (link.primaryMangaId <= 0L || link.bridgeMangaId <= 0L ||
                    link.primaryMangaId == link.bridgeMangaId || link.bridgeUrl.isBlank()
                ) return false
                val prev = merged[link.primaryMangaId]
                if (prev != null && (prev.bridgeMangaId != link.bridgeMangaId ||
                        prev.bridgeSourceId != link.bridgeSourceId || prev.bridgeUrl != link.bridgeUrl)
                ) return false
                if (prev == null) {
                    merged[link.primaryMangaId] = link
                } else {
                    merged[link.primaryMangaId] = prev.copy(
                        maxBridgedChapter = maxOf(prev.maxBridgedChapter, link.maxBridgedChapter),
                        maxReadBridgedChapter = maxOf(prev.maxReadBridgedChapter, link.maxReadBridgedChapter),
                        readChapterNumbers = (prev.readChapterNumbers + link.readChapterNumbers).distinct().sorted(),
                        readRecords = (prev.readRecords + link.readRecords).distinct(),
                        pendingPortableReads = (prev.pendingPortableReads + link.pendingPortableReads).distinct(),
                        updatedAtMillis = maxOf(prev.updatedAtMillis, link.updatedAtMillis),
                    )
                }
            }
            return updateStateLocked(merged)
        }
    }

    private fun validGraph(links: Map<Long, ChapterBridgeLink>): Boolean {
        val donors = links.values.map { it.bridgeMangaId }
        return donors.distinct().size == donors.size &&
            links.all { (id, link) ->
                id > 0L && id == link.primaryMangaId && link.bridgeMangaId > 0L &&
                    link.bridgeMangaId !in links && link.bridgeUrl.isNotBlank()
            }
    }

    private fun updateStateLocked(next: Map<Long, ChapterBridgeLink>): Boolean {
        if (!validGraph(next)) {
            Log.w("TakimiChapterBridgeStore", "Rejected conflicting bridge graph")
            return false
        }
        if (!saveToDiskLocked(next)) return false
        primaryByBridge = next.values.associate { it.bridgeMangaId to it.primaryMangaId }
        _linksByPrimary.value = next.toMap()
        return true
    }

    private fun loadFromDiskLocked() {
        val file = storageFile ?: return
        try {
            val parsed = json.decodeFromString<List<ChapterBridgeLink>>(
                AtomicFile(file).readFully().toString(Charsets.UTF_8),
            )
            val map = parsed.associateBy { it.primaryMangaId }
            require(map.size == parsed.size && validGraph(map)) {
                "Conflicting or invalid persisted bridge graph"
            }
            primaryByBridge = map.values.associate { it.bridgeMangaId to it.primaryMangaId }
            _linksByPrimary.value = map
            loaded = true
        } catch (e: java.io.FileNotFoundException) {
            if (!file.exists() && !File(file.path + ".bak").exists() && !File(file.path + ".new").exists()) {
                loaded = true
            } else {
                Log.e("TakimiChapterBridgeStore", "Cannot read chapter bridges", e)
            }
        } catch (e: Exception) {
            Log.e("TakimiChapterBridgeStore", "Cannot read chapter bridges", e)
        }
    }

    private fun saveToDiskLocked(map: Map<Long, ChapterBridgeLink>): Boolean {
        val file = storageFile ?: return false
        if (!loaded) {
            Log.e("TakimiChapterBridgeStore", "Refusing to overwrite unreadable bridges")
            return false
        }
        val atomicFile = AtomicFile(file)
        try {
            val payload = json.encodeToString(map.values.toList())
            val stream = atomicFile.startWrite()
            try {
                stream.write(payload.toByteArray(Charsets.UTF_8))
                atomicFile.finishWrite(stream)
            } catch (e: Exception) {
                atomicFile.failWrite(stream)
                throw e
            }
            return true
        } catch (e: Exception) {
            Log.e("TakimiChapterBridgeStore", "Cannot save chapter bridges", e)
            return false
        }
    }
}
