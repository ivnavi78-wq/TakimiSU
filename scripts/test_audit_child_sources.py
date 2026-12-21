"""DB-12. Exercise production SQLDelight statements with colliding child URLs and changed IDs."""
import sqlite3
import tempfile
import unittest
from pathlib import Path

from test_database_restore_sql import query, schema


# KMK -->
OLD = 6_100_000_000_000_001_001
NEW = OLD + 1
OTHER = OLD + 2
STEPS = ("migrateSource", "migrateMergedSource", "migrateSourceSavedSearch", "migrateSourceFeed")


class ChildSourcesTest(unittest.TestCase):
    def connect(self, path):
        db = sqlite3.connect(path, isolation_level=None)
        self.addCleanup(db.close)
        db.execute("PRAGMA foreign_keys = ON")
        return db

    def setUp(self):
        self.db = self.connect(":memory:")
        for table, first in (("mangas", "getMangaById"), ("chapters", "getChapterById"),
                             ("merged", "selectByMergeId"), ("saved_search", "findExisting"),
                             ("feed_saved_search", "selectAll")):
            self.db.executescript(schema(table, first))
        self.title(1, 6969, "/first")
        self.title(2, 6969, "/second")
        self.title(10, OLD)
        self.title(11, OTHER)
        for parent, url, child, source, priority, downloads in (
            (1, "/first", 10, OLD, 2, 1), (1, "/first", 11, OTHER, 7, 0),
            (2, "/second", 10, OLD, 4, 0), (2, "/second", None, OLD, 8, 1),
        ):
            self.db.execute(query("merged", "insert"), dict(
                infoManga=child == 10, getChapterUpdates=1, chapterSortMode=2,
                chapterPriority=priority, downloadChapters=downloads, mergeId=parent,
                mergeUrl=url, mangaId=child, mangaUrl="/shared" if child else "/missing",
                mangaSource=source,
            ))
        for key, source in enumerate((OLD, OTHER), 1):
            self.db.execute("INSERT INTO saved_search(_id,source,name) VALUES(?,?,'search')", (key, source))
            self.db.execute(query("feed_saved_search", "insert"),
                            {"sourceId": source, "savedSearch": key, "global": 0})

    def title(self, key, source, url="/shared"):
        self.db.execute("""INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,viewer,
                        chapter_flags,cover_last_modified,date_added)
                        VALUES(?,?,?,'row',0,1,1,0,0,0,0)""", (key, source, url))
        if source != 6969:
            self.db.execute("""INSERT INTO chapters(manga_id,url,name,read,bookmark,last_page_read,
                            chapter_number,source_order,date_fetch,date_upload)
                            VALUES(?,'/chapter','same chapter',0,0,0,1,0,0,0)""", (key,))

    def references(self):
        sql = query("merged", "getBackupReferencesByMergeIds").replace(":ids", "(?,?)")
        return self.db.execute(sql, (1, 2)).fetchall()

    def apply_steps(self, steps):
        for name in steps:
            self.db.execute(query("eh", name), {"oldId": OLD, "newId": NEW})

    def migrate(self):
        # Mirror the single database transaction in MigrateUtils.updateSourceId.
        with self.db:
            self.db.execute("BEGIN")
            self.apply_steps(STEPS)

    def assert_children(self, parent, expected, downloads):
        for name, keys in (("selectMergedMangasById", expected),
                           ("selectMergedMangasForDownloadingById", downloads)):
            rows = self.db.execute(query("merged", name), (parent,))
            self.assertCountEqual([row[0] for row in rows], keys)
        chapters = self.db.execute(query("merged", "selectChaptersByMergedId"), (parent,))
        self.assertCountEqual([row[1] for row in chapters], expected)
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def assert_migrated(self, before):
        self.assertEqual(self.references(), [
            (*row[:-1], NEW if row[-1] == OLD else row[-1]) for row in before
        ])
        for table in ("mangas", "saved_search", "feed_saved_search"):
            rows = self.db.execute(f"SELECT source FROM {table} WHERE source != 6969 ORDER BY _id")
            self.assertEqual(rows.fetchall(), [(NEW,), (OTHER,)])
        self.assert_children(1, [10, 11], [10])
        self.assert_children(2, [10], [])

    def assert_rollback_and_retry(self, trigger):
        def snapshot():
            tables = ("mangas", "chapters", "merged", "saved_search", "feed_saved_search")
            return {table: self.db.execute(f"SELECT * FROM {table} ORDER BY _id").fetchall()
                    for table in tables}

        original = snapshot()
        before = self.references()
        self.db.execute(trigger)
        with self.assertRaisesRegex(sqlite3.IntegrityError, "injected failure"):
            self.migrate()
        self.assertFalse(self.db.in_transaction)
        self.assertEqual(snapshot(), original)
        self.db.execute("DROP TRIGGER stop_migration")
        self.migrate()
        self.assert_migrated(before)

    def test_atomic_source_change_rolls_back_on_second_statement_then_retries(self):
        # Raise only after the first statement has changed this exact child.
        self.assert_rollback_and_retry("""
            CREATE TRIGGER stop_migration BEFORE UPDATE OF manga_source ON merged
            WHEN EXISTS (SELECT 1 FROM mangas WHERE _id = OLD.manga_id
                         AND source = NEW.manga_source AND source != OLD.manga_source)
            BEGIN SELECT RAISE(ABORT, 'injected failure'); END
        """)

    def test_atomic_source_change_rolls_back_on_last_statement_then_retries(self):
        # A late failure must roll back the child links and saved searches too.
        self.assert_rollback_and_retry("""
            CREATE TRIGGER stop_migration BEFORE UPDATE OF source ON feed_saved_search
            BEGIN SELECT RAISE(ABORT, 'injected failure'); END
        """)

    def test_legacy_separate_writes_repair_after_reopen_and_explicit_retry(self):
        # Older versions committed each statement separately. Replay all possible old prefixes.
        before = self.references()
        seed = self.db
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        for length in range(len(STEPS) + 1):
            with self.subTest(length=length):
                path = Path(directory.name) / f"prefix-{length}.db"
                self.db = self.connect(path)
                seed.backup(self.db)
                self.apply_steps(STEPS[:length])
                self.db.close()
                self.db = self.connect(path)
                self.migrate()
                self.assert_migrated(before)

    def test_deleted_id_reused_by_unrelated_title_then_relinked_per_parent(self):
        self.migrate()
        before = self.references()
        self.db.execute(query("mangas", "deleteById"), {"id": 10})
        self.title(10, NEW, "/different")
        self.assert_children(1, [11], [])
        self.assert_children(2, [], [])
        self.assertEqual([row[8] for row in self.references()], [None, 11, None, None])
        self.title(90, NEW)
        identity = {"url": "/shared", "source": NEW}
        self.assertEqual(self.db.execute(query("mangas", "countMangaByUrlAndSource"), identity).fetchone(), (1,))
        child = self.db.execute(query("mangas", "getMangaByUrlAndSource"), identity).fetchone()[0]
        self.assertEqual(child, 90)
        for parent in (1, 2):
            rows = self.db.execute(query("merged", "selectByMergeId"), (parent,))
            reference, = [r[0] for r in rows if r[9:] == ("/shared", NEW)]
            relink = query("merged", "relinkMissingChild")
            self.db.execute(relink, {"referenceId": reference, "mangaId": child})
            self.db.execute(relink, {"referenceId": reference, "mangaId": 11})
            self.assert_children(1, [90, 11], [90])
            self.assert_children(2, [] if parent == 1 else [90], [])
        self.assertEqual(self.references(), [
            (*row[:8], 90 if row[8] == 10 else row[8], *row[9:]) for row in before
        ])
        self.db.execute(query("mangas", "deleteById"), {"id": 1})
        self.assertEqual([row[6] for row in self.references()], [2, 2])
        self.assert_children(2, [90], [])

    def test_source_collision_stays_detectable_by_restore_guard(self):
        self.title(99, NEW)
        self.migrate()
        # MangaRestorer checks this count before its LIMIT 1 lookup. Both originals must survive.
        identity = {"url": "/shared", "source": NEW}
        count = self.db.execute(query("mangas", "countMangaByUrlAndSource"), identity).fetchone()[0]
        self.assertEqual(count, 2)
        matches = self.db.execute(query("mangas", "getAllByUrlAndSource"), identity)
        self.assertCountEqual([row[0] for row in matches], [10, 99])
        self.assert_children(1, [10, 11], [10])
        self.assert_children(2, [10], [])


if __name__ == "__main__":
    unittest.main()
# KMK <--
