"""DB-03 / DB-08. Exercise the actual SQLDelight statements on disposable SQLite files.

Run with python3 scripts/test_audit_sync_order.py -v.  The Android tests exercise
Kotlin event arbitration. These tests isolate scope, transaction order and the
state available to the guard when a writer must re-read after a stale snapshot.
"""
import re
import sqlite3
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from pathlib import Path
from threading import Event

from test_database_restore_sql import SQL, query, schema


# KMK -->
PROJECTIONS = {
    "getMangasForSync": "_id",
    "getSyncMangaState": "_id",
    "getSyncChapterStructure": "manga_id",
    "getSyncCategoryLinks": "manga_id",
    "getSyncHistoryState": "manga_id",
    "getSyncReadingSessionState": "manga_id",
    "getSyncTrackerState": "manga_id",
}


def connect(path):
    db = sqlite3.connect(path, timeout=5)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys=ON")
    return db


def membership(db, owner, favorite, clock):
    """Reproduce the write order after the caller has accepted an event."""
    if favorite:
        statement = query("mangas", "update")
        args = dict.fromkeys(re.findall(r":(\w+)", statement))
        args.update(mangaId=owner, favorite=1, isSyncing=1)
        db.execute(statement, args)
    else:
        db.execute(query("mangas", "applySyncedFavoriteRemoval"), {"mangaId": owner})
    db.execute(query("mangas", "setFavoriteModifiedAt"), {"mangaId": owner, "favoriteModifiedAt": clock})
    db.execute(query("mangas", "resetIsSyncingForManga"), {"mangaId": owner})


def lookup(db, source=1, url="/same"):
    statement = query("mangas", "getSyncMangasBySourceAndUrls").replace(":urls", "(:url)")
    rows = db.execute(statement, {"source": source, "url": url}).fetchall()
    if len(rows) != 1:
        raise AssertionError("Expected exactly one owner")
    return rows[0]


class SyncOrderTest(unittest.TestCase):
    def database(self, page_size=4096):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        path = Path(directory.name) / "profile.db"
        db = connect(path)
        self.addCleanup(db.close)
        db.execute(f"PRAGMA page_size={page_size}")
        self.assertEqual(db.execute("PRAGMA journal_mode=WAL").fetchone()[0], "wal")
        self.assertEqual(db.execute("PRAGMA page_size").fetchone()[0], page_size)
        for table, first in (("mangas", "getMangaById"), ("chapters", "getChapterById"),
                             ("categories", "getCategory"), ("mangas_categories", "insert"),
                             ("history", "getHistoryByMangaId"), ("manga_sync", "delete")):
            db.executescript(schema(table, first))
        history = (SQL / "history.sq").read_text(encoding="utf-8")
        db.executescript(history[history.index("CREATE TABLE reading_sessions"):history.index("insertReadingSession:")])
        return path, db

    @staticmethod
    def seed(db, owner, favorite, clock, read=0, page=0):
        # Same owner URL across different sources. Even hidden rows have dependent data.
        db.execute("""INSERT INTO mangas(_id,source,url,title,status,favorite,favorite_modified_at,
                      initialized,viewer,chapter_flags,cover_last_modified,date_added,version,notes)
                      VALUES(?,?,'/same','Fixture',1,?,?,1,0,0,0,91,7,'keep')""",
                   (owner, owner, favorite, clock))
        db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                      chapter_number,source_order,date_fetch,date_upload)
                      VALUES(?,?,'/one','One',?,1,?,1,0,0,0)""", (owner, owner, read, page))
        db.execute("INSERT INTO mangas_categories(manga_id,category_id) VALUES(?,0)", (owner,))
        db.execute("INSERT INTO history(chapter_id,last_read,time_read) VALUES(?,100,10)", (owner,))
        db.execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(?,?,100,10)",
                   (owner, f"session-{owner}"))
        db.execute("""INSERT INTO manga_sync(manga_id,sync_id,remote_id,title,last_chapter_read,total_chapters,
                      status,score,remote_url,start_date,finish_date) VALUES(?,1,42,'Fixture',3,0,1,0,'',0,0)""",
                   (owner,))

    def assert_scope(self, db, include_read, expected):
        for name, column in PROJECTIONS.items():
            with self.subTest(query=name, readEntries=include_read):
                rows = db.execute(query("mangas", name), {"includeRead": include_read})
                self.assertCountEqual([row[column] for row in rows], expected)

    def test_only_positive_removal_events_travel_outside_the_read_scope(self):
        _, db = self.database()
        with db:
            self.seed(db, 1, True, None)
            self.seed(db, 2, False, 200)
            self.seed(db, 3, False, None, read=1)
            self.seed(db, 4, False, 0, page=4)
            self.seed(db, 5, False, -1, read=1)
            self.seed(db, 6, False, 0)
            self.seed(db, 7, False, -1)
            self.seed(db, 8, True, 0)
        before = db.total_changes
        db.execute("PRAGMA query_only=ON")
        self.assert_scope(db, 0, [1, 2, 8])
        self.assert_scope(db, 1, [1, 2, 3, 4, 5, 8])
        self.assert_scope(db, 0, [1, 2, 8])
        for owner, stamp in enumerate((None, 200, None, 0, -1, 0, -1, 0), start=1):
            row = lookup(db, source=owner)
            self.assertEqual((row["_id"], row["favorite_modified_at"], row["notes"]), (owner, stamp, "keep"))
        self.assertEqual(db.total_changes, before)
        for table in ("mangas", "chapters", "history", "reading_sessions", "mangas_categories", "manga_sync"):
            self.assertEqual(db.execute(f"SELECT count(*) FROM {table}").fetchone()[0], 8)

    def test_replay_advances_removal_clock_without_mutating_reader_state(self):
        _, db = self.database()
        with db:
            self.seed(db, 1, True, 100, page=7)
            self.seed(db, 2, False, None, read=1)
        original = dict(lookup(db))
        peer = dict(lookup(db, 2))

        def details():
            return [db.execute(f"SELECT * FROM {table} ORDER BY _id").fetchall()
                    for table in ("chapters", "history", "reading_sessions", "mangas_categories", "manga_sync")]

        before = details()
        for active, stamp in ((False, 200), (False, 250), (True, 300), (False, 400), (True, 500)):
            with db:
                membership(db, 1, active, stamp)
            now = dict(lookup(db))
            self.assertEqual(now["favorite_modified_at"], stamp)
            self.assertEqual(now["favorite"], active)
            self.assertEqual(now["is_syncing"], 0)
            for field in original.keys() - {"favorite", "favorite_modified_at", "last_modified_at"}:
                self.assertEqual(original[field], now[field], field)
            self.assertEqual(peer, dict(lookup(db, 2)))
            self.assertEqual(details(), before)
            self.assert_scope(db, 0, [1])
        self.assertEqual(db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_concurrent_stale_writer_must_reopen_and_see_the_new_event(self):
        # Hold a real WAL snapshot while the other connection applies the opposite
        # change. No sleeps, clock drift or scheduling order determine the winner.
        for page_size in (4096, 16384):
            for active in (False, True):
                for delayed_time in (200, 300, 400):
                    with self.subTest(page=page_size, readd=active, delayed=delayed_time):
                        path, reader = self.database(page_size)
                        with reader:
                            self.seed(reader, 1, not active, 100)
                        reader.execute("BEGIN")
                        previous = lookup(reader)
                        projected = query("mangas", "getSyncMangaState")
                        before = reader.execute(projected, {"includeRead": 0}).fetchone()
                        ready, release = Event(), Event()

                        def competing_write():
                            with closing(connect(path)) as writer, writer:
                                writer.execute("BEGIN IMMEDIATE")
                                membership(writer, 1, active, 300)
                                ready.set()
                                if not release.wait(5):
                                    raise AssertionError("Writer release timed out")

                        with ThreadPoolExecutor(max_workers=1) as pool:
                            future = pool.submit(competing_write)
                            try:
                                self.assertTrue(ready.wait(5))
                                with closing(connect(path)) as observer:
                                    self.assertEqual(lookup(observer), previous)
                            finally:
                                release.set()
                            future.result(timeout=10)
                        self.assertEqual(lookup(reader), previous)
                        with self.assertRaises(sqlite3.OperationalError) as stale:
                            membership(reader, 1, not active, delayed_time)
                        self.assertEqual(stale.exception.sqlite_errorcode, sqlite3.SQLITE_BUSY_SNAPSHOT)
                        reader.rollback()
                        after = reader.execute(projected, {"includeRead": 0}).fetchone()
                        self.assertNotEqual(after, before)
                        self.assertEqual((after["favorite"], after["favorite_modified_at"]), (active, 300))
                        self.assertEqual(lookup(reader)["is_syncing"], 0)
                        self.assertEqual(after["version"], before["version"])


if __name__ == "__main__":
    unittest.main()
# KMK <--
