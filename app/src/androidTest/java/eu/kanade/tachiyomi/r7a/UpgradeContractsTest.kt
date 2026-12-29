package eu.kanade.tachiyomi.r7a

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.db.SqlDriver
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.DefaultAndroidxSqliteConnectionFactory
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver
import org.junit.Test
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.category.ensureLegacyCategoryIdentities
import tachiyomi.data.category.legacyCategoryKey

// KMK -->
/** Upgrade just the affected v50 tables using the application's generated schema. */
class UpgradeContractsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun SQLiteConnection.number(sql: String) = prepare(sql).use {
        check(it.step())
        it.getLong(0)
    }

    private fun SQLiteConnection.usedPages() = number("PRAGMA page_count") - number("PRAGMA freelist_count")

    private fun SQLiteConnection.plan(sql: String, index: String) = prepare("EXPLAIN QUERY PLAN $sql").use {
        check(it.step() && index in it.getText(3))
    }

    private fun SQLiteConnection.seedChapters() {
        // Integer differences telescope across all titles. Each owner gets at least one chapter.
        val extra = CHAPTERS - TITLES
        val denominator = TITLES * TITLES
        val upperBound = 1 + (2 * extra + TITLES - 1) / TITLES
        execSQL(
            """
            WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n < $upperBound)
            INSERT INTO chapters(_id,manga_id,url,last_modified_at,bookmark,version)
            SELECT (_id-1) + ($extra * (_id-1) * (_id-1) / $denominator) + n, _id, '/c'||n, 0, n=1, 7
            FROM mangas CROSS JOIN seq
            WHERE n <= 1 + ($extra * _id * _id / $denominator)
                         - ($extra * (_id-1) * (_id-1) / $denominator)
            """.trimIndent(),
        )
    }

    private fun SQLiteConnection.verifyFixture() {
        check(number("SELECT count(*) FROM mangas") == TITLES)
        check(number("SELECT count(*) FROM chapters") == CHAPTERS)
        prepare("SELECT manga_id,count(*) FROM chapters GROUP BY manga_id ORDER BY manga_id").use {
            var previous = 0L
            for (id in 1L..TITLES) {
                val end = id + (CHAPTERS - TITLES) * id * id / (TITLES * TITLES)
                check(it.step() && it.getLong(0) == id && it.getLong(1) == end - previous)
                previous = end
            }
            check(previous == CHAPTERS && !it.step())
        }
        check(number("SELECT count(*) FROM mangas WHERE url IS NOT ('/m'||(_id%900)) OR source IS NOT (_id%3)") == 0L)
        val offset = "(manga_id-1) + (${CHAPTERS - TITLES} * (manga_id-1) * (manga_id-1) / ${TITLES * TITLES})"
        check(number("SELECT count(*) FROM chapters WHERE url IS NOT ('/c'||(_id - ($offset)))") == 0L)
        check(number("SELECT count(*) FROM chapters WHERE manga_id=$TITLES AND url='/c498'") == 1L)
        prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
        prepare("PRAGMA integrity_check").use { check(it.step() && it.getText(0) == "ok" && !it.step()) }
    }

    private fun SQLiteConnection.verifyBookmarkVersions() {
        check(number("SELECT count(*) FROM chapters WHERE version=7 AND bookmark_version=0") == CHAPTERS)
        check(number("SELECT count(*) FROM chapters WHERE bookmark=1") == TITLES)
        val owner = number("SELECT version FROM mangas WHERE _id=1")
        repeat(2) { execSQL("UPDATE chapters SET bookmark=0 WHERE _id=1") }
        check(number("SELECT count(*) FROM chapters WHERE _id=1 AND bookmark=0 AND bookmark_version=1 AND version=7") == 1L)
        execSQL("UPDATE chapters SET last_page_read=3 WHERE _id=1")
        check(number("SELECT count(*) FROM chapters WHERE _id=1 AND bookmark_version=1 AND version=8") == 1L)
        check(number("SELECT version FROM mangas WHERE _id=1") == owner + 2)
    }

    private fun SQLiteConnection.verifyLocalHistoryResets() {
        execSQL("PRAGMA foreign_keys=ON")
        check(number("PRAGMA foreign_keys") == 1L)
        check(number("SELECT count(*) FROM local_edit_receipt WHERE singleton=1 AND length(receipt)=32") == 1L)
        check(number("SELECT count(*) FROM local_edit_owner WHERE singleton=1 AND length(database_id)=32") == 1L)
        check(number("SELECT count(*) FROM local_history_global_reset") == 0L)
        check(number("SELECT count(*) FROM local_history_manga_reset") == 0L)
        check(number("SELECT count(*) FROM local_history_chapter_reset") == 0L)
        execSQL("BEGIN")
        try {
            execSQL("INSERT INTO local_history_global_reset VALUES(1,100)")
            execSQL("INSERT INTO local_history_manga_reset VALUES(1,200)")
            execSQL("INSERT INTO local_history_chapter_reset VALUES(1,300)")
            execSQL("DELETE FROM chapters WHERE manga_id=1")
            execSQL("DELETE FROM mangas WHERE _id=1")
            check(number("SELECT count(*) FROM local_history_manga_reset") == 0L)
            check(number("SELECT count(*) FROM local_history_chapter_reset") == 0L)
            check(number("SELECT reset_at_millis FROM local_history_global_reset") == 100L)
        } finally {
            execSQL("ROLLBACK")
        }
        check(number("SELECT count(*) FROM local_history_global_reset") == 0L)
    }

    private fun initializeLegacyCategories(driver: SqlDriver, readingId: Long) {
        val database = Database(
            driver = driver,
            historyAdapter = History.Adapter(last_readAdapter = DateColumnAdapter),
            mangasAdapter = Mangas.Adapter(
                genreAdapter = StringListColumnAdapter,
                update_strategyAdapter = UpdateStrategyColumnAdapter,
                memoAdapter = MemoColumnAdapter,
            ),
            chaptersAdapter = Chapters.Adapter(memoAdapter = MemoColumnAdapter),
        )
        database.transaction {
            val queries = database.category_identityQueries
            check(queries.getIdentities().executeAsList().isEmpty())
            database.ensureLegacyCategoryIdentities()
            val first = queries.getIdentities().executeAsList()
            val key = first.single { it.category_id == readingId }.sync_key
            // Two installations, different IDs, one byte-for-byte stable key for the same shelf.
            check(key == "ea8c8297f5e43ae4b9ef8ef578bf7313" && key == legacyCategoryKey("Читаю 📚"))
            database.ensureLegacyCategoryIdentities()
            check(queries.getIdentities().executeAsList() == first)
        }
    }

    private fun SQLiteConnection.verifyCategoryIdentities() {
        check(number("SELECT count(*) FROM category_identity") == 2L)
        check(
            number(
                "SELECT count(DISTINCT sync_key) FROM category_identity WHERE category_id IN (5,7) " +
                    "AND revision=1 AND length(sync_key)=32 AND sync_key NOT GLOB '*[^0-9a-f]*'",
            ) == 2L,
        )
        execSQL("BEGIN")
        try {
            execSQL("UPDATE category_identity SET revision=revision+1 WHERE category_id=7")
            execSQL("DELETE FROM categories WHERE _id=7")
            execSQL("DELETE FROM categories WHERE _id=5")
            check(number("SELECT count(*) FROM category_identity WHERE category_id IS NULL AND revision=2") == 1L)
            check(number("SELECT count(*) FROM category_identity WHERE category_id IS NULL") == 2L)
            check(number("SELECT last_deleted_id FROM category_id_reservation") == 7L)
        } finally {
            execSQL("ROLLBACK")
        }
        check(number("SELECT last_deleted_id FROM category_id_reservation") == 0L)
        check(number("SELECT count(*) FROM category_identity WHERE category_id IS NOT NULL AND revision=1") == 2L)
    }

    private fun SQLiteConnection.verifySyncLinks() {
        check(number("SELECT count(*) FROM category_link_state") == 0L)
        check(number("SELECT count(*) FROM track_link_state") == 0L)
        execSQL("BEGIN")
        try {
            execSQL("INSERT INTO categories VALUES(29,'Other')")
            execSQL("INSERT INTO category_link_state VALUES(1,29,1,1)")
            execSQL("INSERT INTO track_link_state VALUES(1,4,11,2,1)")
            execSQL("INSERT INTO track_link_state VALUES(1,4,12,4,1)")
            execSQL("INSERT INTO track_link_state VALUES(1,4,13,1,0)")
            execSQL("INSERT OR IGNORE INTO track_link_state VALUES(1,4,14,1,0)")
            execSQL("DELETE FROM categories WHERE _id=29")
            check(number("SELECT count(*) FROM category_link_state") == 0L)
            check(number("SELECT count(*) FROM track_link_state WHERE manga_id=1 AND removed=1") == 2L)
            check(number("SELECT count(*) FROM track_link_state WHERE manga_id=1 AND removed=0") == 1L)
            check(number("SELECT remote_id FROM track_link_state WHERE manga_id=1 AND removed=0") == 13L)
            execSQL("DELETE FROM chapters WHERE manga_id=1")
            execSQL("DELETE FROM mangas WHERE _id=1")
            check(number("SELECT count(*) FROM track_link_state") == 0L)
        } finally {
            execSQL("ROLLBACK")
        }
    }

    @Test
    fun upgradeBothDrivers() {
        System.loadLibrary("sqlcipher")
        exercise("plain") { BundledSQLiteDriver() }
        exercise("cipher") { SQLCipherDriver("test-only".encodeToByteArray(), null, null) }
    }

    private fun exercise(kind: String, factory: () -> SQLiteDriver) {
        val name = "upgrade-$kind.db"
        val (readingId, laterId) = if (kind == "plain") 5L to 7L else 7L to 5L
        val path = context.getDatabasePath(name).absolutePath
        context.deleteDatabase(name)
        val seedStart = SystemClock.elapsedRealtime()
        val before = factory().open(path).use {
            it.execSQL("PRAGMA foreign_keys=ON")
            it.execSQL("CREATE TABLE categories(_id INTEGER PRIMARY KEY,name TEXT NOT NULL)")
            it.execSQL("INSERT INTO categories VALUES(0,''),($readingId,'Читаю 📚'),($laterId,'Later')")
            it.execSQL("CREATE TABLE mangas(_id INTEGER PRIMARY KEY,url TEXT,source INTEGER,description TEXT,favorite INTEGER,last_modified_at INTEGER,version INTEGER,is_syncing INTEGER)")
            it.execSQL(
                """
                CREATE TABLE chapters(
                    _id INTEGER PRIMARY KEY, manga_id INTEGER NOT NULL REFERENCES mangas(_id), url TEXT,
                    read INTEGER NOT NULL DEFAULT 0, bookmark INTEGER NOT NULL, last_page_read INTEGER NOT NULL DEFAULT 0,
                    last_modified_at INTEGER, version INTEGER NOT NULL DEFAULT 0, is_syncing INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            // Before migration, bookmark edits also advanced the chapter's progress version.
            it.execSQL(
                """
                CREATE TRIGGER update_chapter_and_manga_version AFTER UPDATE ON chapters
                WHEN new.is_syncing=0 AND (new.read!=old.read OR new.bookmark!=old.bookmark OR new.last_page_read!=old.last_page_read)
                BEGIN
                    UPDATE chapters SET version=version+1 WHERE _id=new._id;
                    UPDATE mangas SET version=version+1 WHERE _id=new.manga_id AND is_syncing=0;
                END
                """.trimIndent(),
            )
            it.execSQL("CREATE INDEX mangas_url_index ON mangas(url)")
            it.execSQL("CREATE INDEX chapters_manga_id_index ON chapters(manga_id)")
            it.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<$TITLES) INSERT INTO mangas SELECT i,'/m'||(i%900),i%3,NULL,1,0,3,0 FROM seq")
            it.seedChapters()
            it.execSQL("PRAGMA user_version=50")
            it.usedPages()
        }
        val seedMs = SystemClock.elapsedRealtime() - seedStart
        val initialPss = Debug.getPss()
        val start = SystemClock.elapsedRealtime()
        val driver = AndroidxSqliteDriver(
            connectionFactory = DefaultAndroidxSqliteConnectionFactory(factory()),
            databaseType = AndroidxSqliteDatabaseType.FileProvider { path },
            schema = Database.Schema,
            configuration = AndroidxSqliteConfiguration(isForeignKeyConstraintsEnabled = true),
        )
        try {
            driver.execute(null, "UPDATE mangas SET description='one' WHERE _id=1", 0).value
            initializeLegacyCategories(driver, readingId)
        } finally {
            driver.close()
        }
        val elapsed = SystemClock.elapsedRealtime() - start
        val migratedPss = Debug.getPss()
        val verifyStart = SystemClock.elapsedRealtime()
        factory().open(path).use {
            check(it.number("PRAGMA user_version") == Database.Schema.version)
            check(it.number("SELECT count(*) FROM mangas WHERE url='/m1' AND source=1") == 3L)
            it.verifyLocalHistoryResets()
            it.verifyCategoryIdentities()
            it.verifySyncLinks()
            it.verifyFixture()
            it.plan("SELECT * FROM mangas WHERE url='/m1' AND source=1", "idx_mangas_url_source")
            it.plan("SELECT * FROM chapters WHERE manga_id=$TITLES AND url='/c498'", "idx_chapters_manga_url")
            it.execSQL("PRAGMA recursive_triggers=ON")
            it.execSQL("UPDATE mangas SET description=NULL WHERE _id=1")
            it.execSQL("UPDATE mangas SET is_syncing=1,description='remote' WHERE _id=1")
            it.execSQL("UPDATE mangas SET is_syncing=0 WHERE _id=1")
            it.execSQL("UPDATE chapters SET url='/updated' WHERE _id=1")
            check(it.number("SELECT version FROM mangas WHERE _id=1") == 5L)
            check(it.number("SELECT last_modified_at FROM chapters WHERE _id=1") > 0)
            it.verifyBookmarkVersions()
            val verifyMs = SystemClock.elapsedRealtime() - verifyStart
            Log.i(
                "R1-upgrade",
                "$kind ms=$elapsed usedPages=$before->${it.usedPages()} pageSize=${it.number("PRAGMA page_size")} " +
                    "titles=$TITLES chapters=$CHAPTERS seedMs=$seedMs verifyMs=$verifyMs " +
                    "processPssKiB=$initialPss->$migratedPss->${Debug.getPss()} integrity=ok foreignKeys=ok",
            )
        }
        check(context.deleteDatabase(name))
    }

    private companion object {
        const val TITLES = 1_805L
        const val CHAPTERS = 450_000L
    }
}
// KMK <--
