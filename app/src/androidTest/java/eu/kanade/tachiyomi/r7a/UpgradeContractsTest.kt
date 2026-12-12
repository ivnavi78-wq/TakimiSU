package eu.kanade.tachiyomi.r7a

import android.os.SystemClock
import android.util.Log
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.DefaultAndroidxSqliteConnectionFactory
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver
import org.junit.Test
import tachiyomi.data.Database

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

    @Test
    fun upgradeBothDrivers() {
        System.loadLibrary("sqlcipher")
        exercise("plain", { BundledSQLiteDriver() })
        exercise("cipher") { SQLCipherDriver("test-only".encodeToByteArray(), null, null) }
    }

    private fun exercise(kind: String, factory: () -> SQLiteDriver) {
        val name = "upgrade-$kind.db"
        val path = context.getDatabasePath(name).absolutePath
        context.deleteDatabase(name)
        val before = factory().open(path).use {
            it.execSQL("CREATE TABLE mangas(_id INTEGER PRIMARY KEY,url TEXT,source INTEGER,description TEXT,favorite INTEGER,last_modified_at INTEGER,version INTEGER,is_syncing INTEGER)")
            it.execSQL("CREATE TABLE chapters(_id INTEGER PRIMARY KEY,manga_id INTEGER,url TEXT,last_modified_at INTEGER)")
            it.execSQL("CREATE INDEX mangas_url_index ON mangas(url)")
            it.execSQL("CREATE INDEX chapters_manga_id_index ON chapters(manga_id)")
            it.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<1814) INSERT INTO mangas SELECT i,'/m'||(i%900),i%3,NULL,1,0,3,0 FROM seq")
            it.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<32) INSERT INTO chapters(manga_id,url,last_modified_at) SELECT _id,'/c'||i,0 FROM mangas,seq")
            it.execSQL("PRAGMA user_version=50")
            it.usedPages()
        }
        val start = SystemClock.elapsedRealtime()
        val driver = AndroidxSqliteDriver(
            connectionFactory = DefaultAndroidxSqliteConnectionFactory(factory()),
            databaseType = AndroidxSqliteDatabaseType.FileProvider(context, name),
            schema = Database.Schema,
            configuration = AndroidxSqliteConfiguration(isForeignKeyConstraintsEnabled = true),
        )
        try {
            driver.execute(null, "UPDATE mangas SET description='one' WHERE _id=1", 0).value
        } finally {
            driver.close()
        }
        val elapsed = SystemClock.elapsedRealtime() - start
        factory().open(path).use {
            check(it.number("PRAGMA user_version") == Database.Schema.version)
            check(it.number("SELECT count(*) FROM mangas WHERE url='/m1' AND source=1") == 3L)
            check(it.number("SELECT count(*) FROM chapters") == 1814L * 32)
            it.plan("SELECT * FROM mangas WHERE url='/m1' AND source=1", "idx_mangas_url_source")
            it.plan("SELECT * FROM chapters WHERE manga_id=1 AND url='/c2'", "idx_chapters_manga_url")
            it.execSQL("PRAGMA recursive_triggers=ON")
            it.execSQL("UPDATE mangas SET description=NULL WHERE _id=1")
            it.execSQL("UPDATE mangas SET is_syncing=1,description='remote' WHERE _id=1")
            it.execSQL("UPDATE mangas SET is_syncing=0 WHERE _id=1")
            it.execSQL("UPDATE chapters SET url='/updated' WHERE _id=1")
            check(it.number("SELECT version FROM mangas WHERE _id=1") == 5L)
            check(it.number("SELECT last_modified_at FROM chapters WHERE _id=1") > 0)
            Log.i("R1-upgrade", "$kind ms=$elapsed usedPages=$before->${it.usedPages()} pageSize=${it.number("PRAGMA page_size")}")
        }
        check(context.deleteDatabase(name))
    }
}
// KMK <--
