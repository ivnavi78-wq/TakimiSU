"""Synthetic SQLite checks against the actual SQLDelight queries, without user data."""
import re
import sqlite3
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SQL = ROOT / "data/src/main/sqldelight/tachiyomi/data"


def schema(table, first_query):
    raw = (SQL / f"{table}.sq").read_text(encoding="utf-8")
    prefix = raw[:raw.index(f"\n{first_query}:")]
    prefix = re.sub(r"^import .*;\s*$", "", prefix, flags=re.MULTILINE)
    return re.sub(r"\b(INTEGER|TEXT|BLOB) AS (?:Boolean|UpdateStrategy|List<String>|JsonObject)(?=\s|,|\))", r"\1", prefix)


def query(table, name):
    raw = (SQL / f"{table}.sq").read_text(encoding="utf-8")
    return re.search(rf"^{name}:\s*(.*?;)", raw, re.MULTILINE | re.DOTALL).group(1)


class RestoreSqlTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute("PRAGMA foreign_keys = ON")
        self.db.executescript(schema("mangas", "getMangaById"))
        self.db.executescript(schema("chapters", "getChapterById"))
        for manga_id in (1, 2):
            self.db.execute(
                """INSERT INTO mangas(_id, source, url, title, status, favorite, initialized,
                   viewer, chapter_flags, cover_last_modified, date_added, version, is_syncing, notes)
                   VALUES (?, 1, ?, 'fixture', 0, 1, 1, 0, 0, 0, 0, 7, 1, 'keep')""",
                (manga_id, f"/fixture/{manga_id}"),
            )
            self.db.execute(
                """INSERT INTO chapters(_id, manga_id, url, name, read, bookmark, last_page_read,
                   chapter_number, source_order, date_fetch, date_upload, version, is_syncing)
                   VALUES (?, ?, '/chapter', 'fixture', 0, 0, 0, 1, 1, 0, 0, 7, 1)""",
                (manga_id, manga_id),
            )
        self.db.commit()

    def clear_flags(self, manga_id):
        for table in ("mangas", "chapters"):
            self.db.execute(query(table, "resetIsSyncingForManga"), {"mangaId": manga_id})

    def test_restore_clears_only_affected_flags_and_future_reading_increments_version(self):
        self.clear_flags(1)
        for table in ("mangas", "chapters"):
            self.assertEqual(self.db.execute(f"SELECT is_syncing FROM {table} ORDER BY _id").fetchall(),
                             [(0,), (1,)])
        self.db.execute("UPDATE chapters SET last_page_read = 3 WHERE _id = 1")
        self.assertEqual(self.db.execute("SELECT version FROM chapters WHERE _id = 1").fetchone(), (8,))
        self.assertEqual(self.db.execute("SELECT version FROM mangas WHERE _id = 1").fetchone(), (8,))

    def test_remote_removal_updates_only_library_state(self):
        self.db.execute(query("mangas", "applySyncedFavoriteRemoval"), {"mangaId": 1})
        self.db.execute(query("mangas", "setFavoriteModifiedAt"), {"mangaId": 1, "favoriteModifiedAt": 123})
        self.db.execute(query("mangas", "resetIsSyncingForManga"), {"mangaId": 1})
        self.assertEqual(self.db.execute(
            "SELECT favorite, favorite_modified_at, version, is_syncing, notes FROM mangas WHERE _id = 1"
        ).fetchone(), (0, 123, 7, 0, "keep"))

    def test_favorite_without_timestamp_is_in_sync_snapshot(self):
        rows = self.db.execute(query("mangas", "getMangasWithFavoriteTimestamp")).fetchall()
        self.assertEqual(len(rows), 2)

    def test_identity_lookup_counts_duplicate_rows(self):
        self.db.execute("UPDATE mangas SET url = '/fixture/1' WHERE _id = 2")
        result = self.db.execute(query("mangas", "countMangaByUrlAndSource"),
                                 {"url": "/fixture/1", "source": 1}).fetchone()
        self.assertEqual(result, (2,))

    def test_rollback_restores_previous_flags_and_progress(self):
        self.db.execute("BEGIN")
        self.clear_flags(1)
        self.db.execute("UPDATE chapters SET last_page_read = 3 WHERE _id = 1")
        self.db.rollback()
        self.assertEqual(self.db.execute(
            "SELECT is_syncing, version, last_page_read FROM chapters WHERE _id = 1"
        ).fetchone(), (1, 7, 0))


if __name__ == "__main__":
    unittest.main()
