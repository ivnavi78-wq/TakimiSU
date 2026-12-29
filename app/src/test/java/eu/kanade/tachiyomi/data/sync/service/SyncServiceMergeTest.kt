package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryRemoval
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.data.category.legacyCategoryKey

class SyncServiceMergeTest {

    private val syncPreferences = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreferenceStore.InMemoryPreference(Preference.appStateKey("unique_device_id"), "device", ""),
                InMemoryPreferenceStore.InMemoryPreference("sync_service", 0, 0),
            ),
        ),
    )

    private val service = object : SyncService(mockk(), Json, syncPreferences) {
        override suspend fun doSync(syncData: SyncData, beforeUpload: suspend () -> Unit): Backup? = null

        fun merge(local: Backup, remote: Backup) = mergeSyncData(SyncData(backup = local), SyncData(backup = remote))

        fun validateUpload(backup: Backup) = validateOutgoingBackup(backup)
    }

    // KMK -->
    @Test
    fun `category rename and removal follow the shelf during reading including an old writer and a held favorite`() {
        val key = legacyCategoryKey("Было")
        val gone = legacyCategoryKey("Удалено")
        val removal = BackupCategoryRemoval(gone, 2)
        val change = Backup(
            emptyList(),
            listOf(BackupCategory("Стало", 8, 70, syncKey = key, revision = 2)),
            categoryRemovals = listOf(removal),
        )
        for (old in listOf(false, true)) {
            val original = listOf("Было", "Удалено").mapIndexed { index, name ->
                BackupCategory(name, index.toLong(), index + 1L).apply {
                    if (!old) {
                        syncKey = legacyCategoryKey(name)
                        revision = 1
                    }
                }
            }
            for (removed in listOf(false, true)) {
                val entry = manga(true, 99, 80, if (removed) listOf(0L) else listOf(1L, 0L)).apply {
                    categoryLinks = listOf(BackupCategoryLink(0, 1, false), BackupCategoryLink(1, 5, removed))
                }
                val stale = Backup(listOf(entry), original)
                val held = change.copy(backupManga = listOf(manga(false, 99, 80)))
                for ((one, two) in listOf(change to stale, stale to change, held to stale)) {
                    val result = service.merge(one, two).backup!!
                    val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), ProtoBuf.encodeToByteArray(Backup.serializer(), result))
                    for (out in listOf(decoded, service.merge(stale, decoded).backup!!)) {
                        out.categoryRemovals shouldBe listOf(removal)
                        out.backupCategories.single().let {
                            it.name shouldBe "Стало"
                            it.syncKey shouldBe key
                            it.revision shouldBe 2L
                            out.backupManga.single().categories shouldBe listOf(it.order)
                            out.backupManga.single().categoryLinks shouldBe listOf(BackupCategoryLink(it.order, 1, false))
                        }
                    }
                }
                entry.categoryLinks.size shouldBe 2
            }
        }
    }

    @Test
    fun `two independent shelves sharing their name and local id survive repeats and keep separate preferences`() {
        val a = "a".repeat(32)
        val b = "b".repeat(32)
        val c = "c".repeat(32)
        fun shelf(key: String, name: String = "Read", order: Long = 4) = BackupCategory(name, order, order, syncKey = key, revision = 1)
        val first = listOf(shelf(a), shelf(c, "Read (2)", 5))
        val second = listOf(shelf(b))
        val pref = BackupPreference("default_category", IntPreferenceValue(4))
        for ((left, right) in listOf(first to second, second to first)) {
            val plan = SyncCategoryPlan.merge(left, right)
            val repeated = SyncCategoryPlan.merge(second, plan.categories)
            for (current in listOf(plan, repeated)) {
                val rows = current.categories.associateBy { it.syncKey }
                rows.mapValues { it.value.name } shouldBe mapOf(a to "Read", b to "Read (3)", c to "Read (2)")
                rows.getValue(b).revision shouldBe 2L
                for (original in listOf(first, second)) {
                    val owner = rows.getValue(original.first().syncKey)
                    val mapped = SyncMergePolicy.remapCategoryPreferences(listOf(pref), original, current)
                    mapped.single().value shouldBe IntPreferenceValue(owner.id.toInt())
                    current.remapOrders(listOf(4), original.associateBy { it.order }) shouldBe listOf(owner.order)
                }
            }
        }
    }

    @Test
    fun `equal revisions resolve deterministically and a more recent removal clears the last shelf`() {
        val key = "d".repeat(32)
        fun active(name: String, revision: Long) = Backup(
            listOf(manga(true, 5, 50, listOf(5))),
            listOf(BackupCategory(name, 5, 1, syncKey = key, revision = revision)),
        )
        fun deleted(revision: Long) = Backup(emptyList(), categoryRemovals = listOf(BackupCategoryRemoval(key, revision)))
        for (another in listOf(active("Z", 2), deleted(2))) {
            val current = active("A", 2)
            for ((x, y) in listOf(current to another, another to current)) {
                val winner = service.merge(x, y).backup!!
                winner.backupCategories.single().name shouldBe "A"
                winner.categoryRemovals.isEmpty() shouldBe true
                val cleared = service.merge(winner, deleted(3)).backup!!
                cleared.backupCategories.isEmpty() shouldBe true
                cleared.backupManga.single().categories.isEmpty() shouldBe true
                val replayed = service.merge(current, cleared).backup!!
                replayed.categoryRemovals shouldBe deleted(3).categoryRemovals
                service.merge(replayed, active("New", 4)).backup!!.backupCategories.single().name shouldBe "New"
            }
        }
    }

    @Test
    fun `disabled category sync keeps the remote definition and ignores local deletion`() {
        val settings = SyncPreferences(
            InMemoryPreferenceStore(
                sequenceOf(
                    InMemoryPreferenceStore.InMemoryPreference("sync_categories", false, true),
                    InMemoryPreferenceStore.InMemoryPreference("sync_service", 0, 0),
                ),
            ),
        )
        settings.getSyncSettings().categories shouldBe false
        val disabled = object : SyncService(mockk(), Json, settings) {
            override suspend fun doSync(syncData: SyncData, beforeUpload: suspend () -> Unit): Backup? = null
            fun merge(local: Backup, remote: Backup) = mergeSyncData(SyncData(local), SyncData(remote))
        }
        val key = "d".repeat(32)
        val local = Backup(emptyList(), categoryRemovals = listOf(BackupCategoryRemoval(key, 8)))
        val remote = Backup(
            listOf(manga(true, 2, 100, listOf(7))),
            listOf(BackupCategory("Keep", 7, 4, syncKey = key, revision = 2)),
            categoryRemovals = listOf(BackupCategoryRemoval("b".repeat(32), 4)),
        )
        val out = disabled.merge(local, remote).backup!!
        out.categoryRemovals shouldBe remote.categoryRemovals
        out.backupCategories.single().syncKey shouldBe key
        categoryNames(out) shouldBe listOf("Keep")
    }

    @Test
    fun `malformed and conflicting category identities never reach publication`() {
        val key = "a".repeat(32)
        val active = BackupCategory("A", 1, syncKey = key, revision = 1)
        val removal = BackupCategoryRemoval(key, 2)
        val bad = listOf(
            Backup(emptyList(), listOf(active), categoryRemovals = listOf(removal)),
            Backup(emptyList(), listOf(active, BackupCategory("B", 2, syncKey = key, revision = 3))),
            Backup(emptyList(), categoryRemovals = listOf(removal, removal)),
            Backup(emptyList(), listOf(BackupCategory("Bad", 3, syncKey = key))),
            Backup(emptyList(), listOf(BackupCategory("Bad", 3, revision = 1))),
            Backup(emptyList(), categoryRemovals = listOf(removal.copy(syncKey = "G".repeat(32)))),
            Backup(emptyList(), categoryRemovals = listOf(removal.copy(revision = Long.MAX_VALUE))),
            Backup(emptyList(), categoryRemovals = listOf(removal.copy(revision = -1))),
        )
        for (invalid in bad) {
            assertThrows(IllegalStateException::class.java) { service.validateUpload(invalid) }
            assertThrows(IllegalStateException::class.java) { service.merge(Backup(emptyList()), invalid) }
        }
    }

    @Test
    fun `moves and unlinks survive a higher page version and reversed category orders in both directions`() {
        val moved = Backup(
            listOf(
                manga(true, 2, 100, listOf(7)).apply {
                    categoryLinks = listOf(BackupCategoryLink(8, 2, true), BackupCategoryLink(7, 1, false))
                    trackLinks = listOf(BackupTrackLink(1, 123, 2, true))
                },
            ),
            listOf(BackupCategory("A", 8), BackupCategory("B", 7)),
        )
        val reading = Backup(
            listOf(
                manga(true, 40, 100, listOf(7, 9)).apply {
                    categoryLinks = listOf(BackupCategoryLink(7, 1, false))
                    tracking = listOf(BackupTracking(1, 8, mediaId = 123, lastChapterRead = 40f), BackupTracking(2, 7, mediaId = 1))
                    trackLinks = listOf(BackupTrackLink(1, 123, 1, false))
                },
            ),
            listOf(BackupCategory("A", 7), BackupCategory("B", 8), BackupCategory("C", 9)),
        )
        for ((first, second) in listOf(moved to reading, reading to moved)) {
            val result = service.merge(first, second).backup!!
            val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), ProtoBuf.encodeToByteArray(Backup.serializer(), result))
            for (output in listOf(result, decoded, service.merge(reading, decoded).backup!!)) {
                val entry = output.backupManga.single()
                val shelves = output.backupCategories.associate { it.order to it.name }
                categoryNames(output).toSet() shouldBe setOf("B", "C")
                entry.categoryLinks.associate { shelves.getValue(it.order) to it.removed } shouldBe mapOf("A" to true, "B" to false)
                entry.tracking.single().syncId shouldBe 2
                entry.trackLinks shouldBe listOf(BackupTrackLink(1, 123, 2, true))
                entry.version shouldBe 40L
            }
        }
        reading.backupManga.single().tracking.size shouldBe 2
        moved.backupManga.single().categoryLinks.first().order shouldBe 8L
    }

    @Test
    fun `unversioned snapshots cannot undo a removal and a later explicit reconnect survives`() {
        val cleared = manga(true, 1, 50).apply {
            categoryLinks = listOf(BackupCategoryLink(1, 2, true))
            trackLinks = listOf(BackupTrackLink(3, 6, 2, true))
        }
        val old = manga(true, 99, 50, listOf(1)).apply {
            @Suppress("DEPRECATION")
            tracking = listOf(BackupTracking(3, 8, mediaIdInt = 6))
        }
        for ((left, right) in listOf(old to cleared, cleared to old)) {
            val row = mergedManga(left, right)
            row.categories.isEmpty() shouldBe true
            row.tracking.isEmpty() shouldBe true
            row.categoryLinks.single() shouldBe BackupCategoryLink(0, 2, true)
            row.trackLinks shouldBe cleared.trackLinks
        }
        for (revision in listOf(2L, 3L)) {
            old.categoryLinks = listOf(BackupCategoryLink(1, revision, false))
            old.trackLinks = listOf(BackupTrackLink(3, 6, revision, false))
            for ((left, right) in listOf(old to cleared, cleared to old)) {
                val row = mergedManga(left, right)
                row.categories shouldBe listOf(0L)
                row.tracking.single().getTrackImpl().remoteId shouldBe 6L
                row.trackLinks shouldBe old.trackLinks
            }
        }
        old.tracking = listOf(BackupTracking(3, 8, mediaId = 88))
        old.trackLinks = emptyList()
        val other = mergedManga(cleared, old)
        other.tracking.single().mediaId shouldBe 88L
        other.trackLinks shouldBe cleared.trackLinks
    }

    @Test
    fun `a stale third writer cannot revive the old binding or transfer its progress to the new work`() {
        fun copy(links: List<BackupTrackLink>, media: Long?, progress: Float) = Backup(
            listOf(
                manga(true, 5, 100).apply {
                    trackLinks = links
                    tracking = if (media == null) emptyList() else listOf(BackupTracking(3, 7, mediaId = media, lastChapterRead = progress))
                },
            ),
        )
        val removed = BackupTrackLink(3, 11, 2, true)
        val connected = BackupTrackLink(3, 22, 1, false)
        val detached = copy(listOf(removed), null, 0f)
        val rebound = copy(listOf(connected, removed), 22, 4f)
        val stale = copy(listOf(removed.copy(revision = 1, removed = false)), 11, 97f)
        val legacy = copy(emptyList(), 11, 102f)
        fun merge(a: Backup, b: Backup) = service.merge(a, b).backup!!
        for (previous in listOf(stale, legacy)) {
            val inputs = listOf(detached, rebound, previous)
            for (a in inputs) {
                for (b in inputs - a) {
                    val c = inputs.single { it !== a && it !== b }
                    for (out in listOf(merge(merge(a, b), c), merge(a, merge(b, c)))) {
                        val row = merge(previous, out).backupManga.single()
                        row.tracking.single().mediaId shouldBe 22L
                        row.tracking.single().lastChapterRead shouldBe 4f
                        row.trackLinks.toSet() shouldBe setOf(connected, removed)
                    }
                }
            }
        }
        // Rebinding a second time keeps evidence for both former works, even with no live row left.
        val removedAgain = connected.copy(revision = 2, removed = true)
        val off = merge(rebound, copy(listOf(removedAgain), null, 0f))
        val final = merge(stale, merge(rebound, off)).backupManga.single()
        final.tracking.isEmpty() shouldBe true
        final.trackLinks.toSet() shouldBe setOf(removedAgain, removed)
        // Two independently connected works need an explicit decision.
        val collision = copy(listOf(connected), 22, 4f)
        assertThrows(IllegalStateException::class.java) { merge(collision, stale) }
        assertThrows(IllegalStateException::class.java) { merge(stale, collision) }
    }

    @Test
    fun `held and one sided entries retain correctly mapped removals`() {
        val remote = manga(false, 3, 200).apply {
            categoryLinks = listOf(BackupCategoryLink(1, 5, true))
            trackLinks = listOf(BackupTrackLink(7, 8, 5, true))
        }
        for (local in listOf(emptyList(), listOf(manga(true, 3, 200)))) {
            val output = service.merge(Backup(local, listOf(BackupCategory("Other", 1))), Backup(listOf(remote), categories)).backup!!
            val entry = output.backupManga.single()
            entry.categoryLinks.single().let { link ->
                output.backupCategories.single { it.order == link.order }.name shouldBe "Reading"
                link.removed shouldBe true
            }
            entry.trackLinks shouldBe remote.trackLinks
        }
    }

    @Test
    fun `reject malformed or contradictory edits before first upload and merge`() {
        val category = BackupCategoryLink(1, 1, true)
        val track = BackupTrackLink(7, 8, 1, true)
        val bad = listOf(
            listOf(category, category),
            listOf(category.copy(order = 3)),
            listOf(category.copy(order = -1)),
            listOf(category.copy(revision = -1)),
            listOf(category.copy(removed = false)),
        ).map { edits -> manga(true, 1, 0).apply { categoryLinks = edits } } + listOf(
            listOf(track, track),
            listOf(track.copy(mediaId = 0)),
            listOf(track.copy(syncId = Long.MAX_VALUE)),
            listOf(track.copy(revision = Long.MAX_VALUE)),
            listOf(track.copy(revision = 0)),
            listOf(track.copy(removed = false)),
        ).map { edits -> manga(true, 1, 0).apply { trackLinks = edits } } + listOf(
            manga(true, 1, 0, listOf(1)).apply { categoryLinks = listOf(category) },
            manga(true, 1, 0).apply {
                tracking = listOf(BackupTracking(7, 1, mediaId = 9))
                trackLinks = listOf(track.copy(removed = false))
            },
            manga(true, 1, 0).apply {
                tracking = listOf(BackupTracking(7, 1, mediaId = 8))
                trackLinks = listOf(track)
            },
        )
        for (entry in bad) {
            val backup = Backup(listOf(entry), categories)
            assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) { service.validateUpload(backup) }
            assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) { service.merge(Backup(emptyList()), backup) }
        }
    }
    // KMK <--

    @Test
    fun `first upload refuses connection secrets and local identity preferences`() {
        service.validateUpload(Backup(emptyList()))
        for (key in listOf("connection_sync_client_api_key", "connection_webdav_password", "connection_google_drive_refresh_token", "takimisu_pinned_manga_ids_v1")) {
            val backup = Backup(emptyList(), backupPreferences = listOf(BackupPreference(key, StringPreferenceValue("fixture"))))
            assertThrows(IllegalStateException::class.java) { service.validateUpload(backup) }
        }
    }

    private val categories = listOf(BackupCategory(name = "Reading", order = 1))

    private fun manga(
        favorite: Boolean,
        version: Long,
        favoriteModifiedAt: Long?,
        categories: List<Long> = emptyList(),
        dateAdded: Long = 0,
    ) = BackupManga(source = 1, url = "/manga/1", title = "Manga").apply {
        this.favorite = favorite
        this.version = version
        this.favoriteModifiedAt = favoriteModifiedAt
        this.categories = categories
        this.dateAdded = dateAdded
    }

    private fun mergedBackup(local: BackupManga, remote: BackupManga): Backup = service.merge(
        local = Backup(backupManga = listOf(local), backupCategories = categories),
        remote = Backup(backupManga = listOf(remote), backupCategories = categories),
    ).backup!!

    private fun mergedManga(local: BackupManga, remote: BackupManga): BackupManga =
        mergedBackup(local, remote).backupManga.single()

    private fun categoryNames(backup: Backup): List<String> {
        val byOrder = backup.backupCategories.associateBy { it.order }
        return backup.backupManga.single().categories.map { byOrder.getValue(it).name }
    }

    @Test
    fun `a removal survives a later library update on the other device`() {
        // The other device refreshed the entry after this one removed it, so its version is higher
        val local = manga(favorite = false, version = 3, favoriteModifiedAt = 200)
        val remote = manga(favorite = true, version = 5, favoriteModifiedAt = 100, categories = listOf(1))

        val merged = mergedManga(local, remote)

        merged.favorite shouldBe false
        merged.favoriteModifiedAt shouldBe 200
        merged.version shouldBe 5
    }

    @Test
    fun `a re-add on the other device wins over an older removal with a higher version`() {
        val local = manga(favorite = false, version = 5, favoriteModifiedAt = 100)
        val remote = manga(favorite = true, version = 3, favoriteModifiedAt = 200, categories = listOf(1), dateAdded = 42)

        val backup = mergedBackup(local, remote)
        val merged = backup.backupManga.single()

        merged.favorite shouldBe true
        merged.favoriteModifiedAt shouldBe 200
        merged.dateAdded shouldBe 42
        categoryNames(backup) shouldContainExactly listOf("Reading")
    }

    @Test
    fun `the newer version keeps its library state when it also changed it last`() {
        val local = manga(favorite = true, version = 5, favoriteModifiedAt = 200, categories = listOf(1))
        val remote = manga(favorite = false, version = 3, favoriteModifiedAt = 100)

        val backup = mergedBackup(local, remote)
        val merged = backup.backupManga.single()

        merged.favorite shouldBe true
        categoryNames(backup) shouldContainExactly listOf("Reading")
    }

    @Test
    fun `a missing library change time counts as the oldest`() {
        val local = manga(favorite = true, version = 5, favoriteModifiedAt = null)
        val remote = manga(favorite = false, version = 3, favoriteModifiedAt = 100)

        mergedManga(local, remote).favorite shouldBe false
    }

    // KMK -->
    @Test
    fun `tied explicit library actions preserve both complete rows and only hold the conflicting owner`() {
        val added = manga(true, 7, 200, listOf(1)).apply {
            notes = "added"
            chapters = listOf(chapter("A").apply { bookmark = true })
        }
        val removed = manga(false, 3, 200).apply {
            notes = "removed"
            chapters = listOf(chapter("B").apply { read = true })
        }
        val other = BackupManga(source = 2, url = added.url, title = "Other")
        for ((local, remote) in listOf(added to removed, removed to added)) {
            val outgoing = service.merge(
                Backup(backupManga = listOf(local, other), backupCategories = categories),
                Backup(backupManga = listOf(remote), backupCategories = categories),
            ).backup!!
            service.favoriteConflicts shouldBe setOf(1L to added.url)
            service.chapterConflicts.size shouldBe 0
            val saved = outgoing.backupManga.single { it.source == 1L }
            saved.favorite shouldBe remote.favorite
            saved.version shouldBe remote.version
            saved.notes shouldBe remote.notes
            saved.chapters shouldBe remote.chapters
            val categoryByOrder = outgoing.backupCategories.associateBy { it.order }
            saved.categories.map { categoryByOrder.getValue(it).name } shouldBe remote.categories.map { "Reading" }
            SyncSnapshotPolicy.withoutConflicts(outgoing.backupManga, service.favoriteConflicts).single().source shouldBe 2L
            added.chapters.single().bookmark shouldBe true
            removed.chapters.single().read shouldBe true
        }
        mergedManga(removed, manga(true, 4, 201)).favorite shouldBe true
        service.favoriteConflicts.size shouldBe 0
    }

    @Test
    fun `unclocked reading history cannot conflict with an unclocked favorite`() {
        val read = manga(false, 7, null)
        val favorite = manga(true, 3, null)
        mergedManga(read, favorite).favorite shouldBe true
        mergedManga(favorite, read).favorite shouldBe true
        service.favoriteConflicts.size shouldBe 0
    }

    private fun chapter(name: String, dateFetch: Long = 10, scanlator: String? = null) = BackupChapter(
        "/shared",
        name,
        scanlator = scanlator,
        dateFetch = dateFetch,
        chapterNumber = 1f,
        version = 3,
    )

    private fun releaseHistory(chapter: BackupChapter, session: BackupReadingSession) = BackupHistory(
        chapter.url,
        session.endedAtMillis,
        session.durationMillis,
        listOf(session),
        SyncChapterIdentityPolicy.identity(chapter),
    )

    private fun entry(chapters: List<BackupChapter> = emptyList(), history: List<BackupHistory> = emptyList()) =
        BackupManga(source = 1, url = "/manga/1", chapters = chapters, history = history)

    @Test
    fun `shared URL releases preserve separate progress history and sessions across protobuf round trip`() {
        val localFirst = chapter("First").apply {
            read = true
            lastPageRead = 10
        }
        val localSecond = chapter("Second").apply { bookmark = true }
        val remoteFirst = chapter("First", dateFetch = 500).apply { lastPageRead = 3 }
        val remoteSecond = chapter("Second", dateFetch = 600)
        val firstSession = BackupReadingSession("first-session", 100, 20)
        val secondSession = BackupReadingSession("second-session", 200, 30)
        val local = entry(listOf(localFirst, localSecond), listOf(releaseHistory(localFirst, firstSession)))
        val remote = entry(
            listOf(remoteSecond, remoteFirst),
            listOf(releaseHistory(remoteSecond, secondSession), releaseHistory(remoteFirst, firstSession)),
        )

        val merged = mergedBackup(local, remote)
        val saved = merged.backupManga.single()
        saved.chapters.map { it.name } shouldContainExactly listOf("First", "Second")
        saved.chapters.map { it.read } shouldContainExactly listOf(true, false)
        saved.chapters.map { it.bookmark } shouldContainExactly listOf(false, true)
        saved.chapters.map { it.lastPageRead } shouldContainExactly listOf(10L, 0L)
        saved.history.map { it.chapterIdentity?.name } shouldContainExactly listOf("First", "Second")
        saved.history.map { it.readDuration } shouldContainExactly listOf(20L, 30L)
        saved.history.map { it.readingSessions } shouldContainExactly listOf(listOf(firstSession), listOf(secondSession))

        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), ProtoBuf.encodeToByteArray(Backup.serializer(), merged))
        service.validateUpload(decoded)
        mergedManga(decoded.backupManga.single(), remote).history shouldBe saved.history
        local.history.single().chapterIdentity?.dateFetch shouldBe 10L
        remote.history.last().chapterIdentity?.dateFetch shouldBe 500L
    }

    @Test
    fun `legacy history binds to its unique origin chapter when another release appears`() {
        val localFirst = chapter("First", scanlator = " ")
        val remoteFirst = chapter("First", dateFetch = 500)
        val remoteSecond = chapter("Second")
        val firstSession = BackupReadingSession("first-session", 100, 20)
        val secondSession = BackupReadingSession("second-session", 200, 30)
        val local = entry(listOf(localFirst), listOf(BackupHistory("/shared", 100, 20, listOf(firstSession))))
        val remote = entry(
            listOf(remoteFirst, remoteSecond),
            listOf(releaseHistory(remoteSecond, secondSession)),
        )

        val merged = mergedManga(local, remote)
        merged.chapters.size shouldBe 2
        merged.history.map { it.chapterIdentity?.name } shouldContainExactly listOf("First", "Second")
        merged.history.map { it.readingSessions.single().id } shouldContainExactly listOf("first-session", "second-session")
        mergedManga(merged, remote).history shouldBe merged.history
        local.history.single().chapterIdentity shouldBe null
    }

    @Test
    fun `unique URL keeps rename and newer deliberate progress reset with its history`() {
        val old = chapter("Old title").apply {
            read = true
            lastPageRead = 9
        }
        val renamed = chapter("New title", dateFetch = 500).apply { version = 4 }
        val firstSession = BackupReadingSession("first-session", 100, 20)
        val secondSession = BackupReadingSession("second-session", 200, 30)
        val local = entry(listOf(old), listOf(releaseHistory(old, firstSession)))
        val remote = entry(listOf(renamed), listOf(releaseHistory(renamed, secondSession)))

        val merged = mergedManga(local, remote)
        merged.chapters.single().name shouldBe "New title"
        merged.chapters.single().read shouldBe false
        merged.chapters.single().lastPageRead shouldBe 0L
        merged.history.single().chapterIdentity shouldBe null
        merged.history.single().readingSessions shouldContainExactly listOf(firstSession, secondSession)
    }

    @Test
    fun `history-only exchanges retain release identity and reject unresolved legacy or reused sessions`() {
        val first = chapter("First")
        val second = chapter("Second")
        val session = BackupReadingSession("first-session", 100, 20)
        val otherSession = BackupReadingSession("second-session", 200, 30)
        val local = entry(history = listOf(releaseHistory(first, session)))
        val remote = entry(history = listOf(releaseHistory(second, otherSession)))

        val merged = mergedManga(local, remote)
        merged.chapters shouldBe emptyList()
        merged.history.map { it.chapterIdentity?.name } shouldContainExactly listOf("First", "Second")
        mergedManga(merged, remote).history shouldBe merged.history
        val unknown = entry(history = listOf(BackupHistory("/shared", 100, 20)))
        assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) { mergedManga(unknown, remote) }
        val conflicting = entry(history = listOf(releaseHistory(second, session)))
        assertThrows(IllegalStateException::class.java) { mergedManga(local, conflicting) }
    }
    // KMK <--
}
