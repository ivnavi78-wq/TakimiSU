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
    return re.sub(r"\b(INTEGER|TEXT|BLOB) AS (?:Boolean|UpdateStrategy|List<String>|List<Long>|JsonObject|Date)(?=\s|,|\))", r"\1", prefix)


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

    def test_reserved_edit_ids_survive_cleanup_network_batch_and_restore(self):
        self.db.executescript(schema("merged", "selectByMergeId"))
        highest = query("mangas", "highestMangaId")
        cached_edit_id = self.db.execute(highest).fetchone()[0]
        self.db.execute("UPDATE mangas SET favorite=0 WHERE _id=?", (cached_edit_id,))
        self.db.execute(query("mangas", "deleteNonLibraryManga").replace(":sourceIds", "(1)"), {"keepReadManga": 1})
        self.assertEqual(self.db.execute(highest).fetchone(), (1,))
        args = dict(source=999, url="/network", artist=None, author=None, description=None,
                    genre=None, title="network", status=0, thumbnailUrl=None, favorite=0,
                    lastUpdate=0, nextUpdate=0, initialized=1, viewerFlags=0, chapterFlags=0,
                    coverLastModified=0, dateAdded=0, updateStrategy=0, calculateInterval=0,
                    version=0, notes="", memo=b"{}")
        section = (SQL / "mangas.sq").read_text(encoding="utf-8").split("insertNetworkManga {", 1)[1]
        network_insert = section.split(";", 1)[0]
        largest = self.db.execute(highest).fetchone()[0]
        for url in ("/network", "/network", "/second"):
            args.update(newId=max(cached_edit_id, largest)+1, url=url)
            self.db.execute(network_insert, args)
            largest = self.db.execute(highest).fetchone()[0]
        self.assertEqual(self.db.execute("SELECT _id,url FROM mangas WHERE source=999 ORDER BY _id").fetchall(),
                         [(3, "/network"), (4, "/second")])
        self.db.execute(query("mangas", "deleteById"), {"id": largest})
        cleared_edit_id = largest
        args.update(newId=max(cleared_edit_id, self.db.execute(highest).fetchone()[0])+1, url="/restored")
        self.db.execute(query("mangas", "insert"), args)
        self.assertEqual(self.db.execute(query("mangas", "selectLastInsertedRowId")).fetchone(), (5,))
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_export_detects_unchanged_count_and_version_with_changed_chapter_payload(self):
        self.db.execute("UPDATE chapters SET is_syncing=0")
        self.db.execute("UPDATE mangas SET is_syncing=0")
        export = query("chapters", "getBackupChaptersByMangaIds").replace(":mangaIds", "(1,2)")
        def state():
            return [self.db.execute(query("mangas", name), {"includeRead": 1}).fetchall()
                    for name in ("getSyncMangaState", "getSyncChapterStructure")]
        guards = state()
        previous = self.db.execute(export).fetchall()
        for change in ("name='new'", "scanlator='new'", "date_upload=900",
                       "source_order=12", "memo=CAST('{\"note\":1}' AS BLOB)", "bookmark_version=3"):
            self.db.execute("UPDATE chapters SET " + change + " WHERE _id=1")
            self.assertEqual(state(), guards)
            current = self.db.execute(export).fetchall()
            self.assertNotEqual(previous[0], current[0])
            self.assertEqual(previous[1], current[1])
            previous = current

    def test_nonpositive_membership_times_do_not_export_nonmembers(self):
        self.db.execute("UPDATE mangas SET favorite=0")
        self.db.execute("UPDATE chapters SET last_page_read=7 WHERE manga_id=1")
        for stamp in (None, 0, -1):
            self.db.execute("UPDATE mangas SET favorite_modified_at=?", (stamp,))
            for name in ("getMangasForSync", "getSyncMangaState", "getSyncChapterStructure"):
                with self.subTest(stamp=stamp, query=name):
                    sql = query("mangas", name)
                    self.assertEqual([], self.db.execute(sql, {"includeRead": 0}).fetchall())
                    self.assertEqual({1}, {row[0] for row in self.db.execute(sql, {"includeRead": 1})})

    def test_read_entries_use_one_owner_set_for_export_and_guards(self):
        self.db.execute("UPDATE mangas SET favorite=0")
        self.db.execute("UPDATE mangas SET favorite_modified_at=NULL WHERE _id=1")
        self.db.execute("UPDATE mangas SET favorite_modified_at=200 WHERE _id=2")
        self.db.execute("UPDATE chapters SET last_page_read=7 WHERE manga_id=1")
        for name in ("getMangasForSync", "getSyncMangaState", "getSyncChapterStructure"):
            sql = query("mangas", name)
            def owners(enabled):
                return {r[0] for r in self.db.execute(sql, {"includeRead": enabled})}
            self.assertEqual({2}, owners(0))
            self.assertEqual({1, 2}, owners(1))
            self.db.execute("UPDATE chapters SET read=1, last_page_read=0 WHERE manga_id=1")
            self.assertEqual({1, 2}, owners(1))
            self.db.execute("UPDATE chapters SET read=0 WHERE manga_id=1")
            self.assertEqual({2}, owners(1))
            self.db.execute("UPDATE chapters SET last_page_read=7 WHERE manga_id=1")

    def test_backup_special_sections_preserve_owner_rows_and_order(self):
        sections = [
            ("merged", "selectByMergeId", "getBackupReferencesByMergeIds",
             [(5, 1, 1, 0, 4, 1, 2, "/group", None, "/missing", 9),
              (8, 0, 1, 1, 3, 0, 1, "/group", 2, "/child", 8)], None),
            ("search_metadata", "selectAll", "getBackupMetadataByMangaIds",
             [(1, None, "extra", None, 1), (2, "user", "extra", "idx", 2)], None),
            ("search_tags", "selectByMangaId", "getBackupTagsByMangaIds",
             [(8, 1, None, "tag", 0), (2, 2, "ns", "tag", 1), (3, 1, "ns", "other", 0)], 1),
            ("search_titles", "selectByMangaId", "getBackupTitlesByMangaIds",
             [(8, 1, "title", 0), (2, 2, "title", 1), (3, 1, "alias", 2)], 1),
        ]
        for table, first, batch, rows, skip_id in sections:
            with self.subTest(table=table):
                self.db.executescript(schema(table, first))
                params = ",".join("?" for _ in rows[0])
                self.db.executemany(f"INSERT INTO {table} VALUES ({params})", rows)
                original = query(table, "selectByMergeId" if table == "merged" else "selectByMangaId")
                for ids in [(1,), (2,), (1, 2, 99)]:
                    expected = [row[skip_id:] for owner in ids for row in self.db.execute(original, (owner,))]
                    sql = query(table, batch).replace(":ids", "(" + ",".join("?" for _ in ids) + ")")
                    self.assertEqual(self.db.execute(sql, ids).fetchall(), expected)

    def test_metadata_restore_skips_existing_owner_and_rolls_back_invalid_children(self):
        self.db.executescript(schema("search_metadata", "selectAll"))
        self.db.executescript(schema("search_titles", "selectByMangaId"))
        lookup = query("search_metadata", "existingOwner")

        def restore(owner, title):
            with self.db:
                if self.db.execute(lookup, {"mangaId": owner}).fetchone() is not None:
                    return
                self.db.execute(query("search_metadata", "upsert"), {
                    "mangaId": owner, "uploader": None, "extra": "local", "indexedExtra": None, "extraVersion": 1,
                })
                self.db.execute(query("search_titles", "insert"), (owner, title, 1))

        restore(1, "Original alias")
        restore(1, "Replacement")
        self.assertEqual(self.db.execute("SELECT title FROM search_titles").fetchall(), [("Original alias",)])
        with self.assertRaises(sqlite3.IntegrityError):
            restore(2, None)
        self.assertIsNone(self.db.execute(lookup, {"mangaId": 2}).fetchone())

    def test_saved_search_identity_and_feed_order(self):
        self.db.executescript(schema("saved_search", "findExisting"))
        self.db.executescript(schema("feed_saved_search", "selectAll"))
        self.db.executemany("INSERT INTO saved_search VALUES (?, 8, 'same', ?, ?)", [
            (1, None, None), (2, "", None), (3, None, ""), (4, None, None),
        ])
        find = query("saved_search", "findExisting")
        for key, filters, expected in [(None, None, 1), ("", None, 2), (None, "", 3)]:
            args = {"source": 8, "name": "same", "query": key, "filtersJson": filters}
            self.assertEqual(self.db.execute(find, args).fetchone(), (expected,))
        self.db.executemany("INSERT INTO feed_saved_search VALUES (?, 8, ?, ?, ?)", [
            (1, 1, 0, 5), (2, 2, 0, 1), (3, 3, 0, 1), (4, None, 0, 2),
            (5, 3, 1, 6), (6, 1, 1, 3), (7, None, 1, 2),
        ])
        self.db.execute("PRAGMA reverse_unordered_selects=1")
        for global_feed, expected in [(True, [1, 3]), (False, [2, 3, 1])]:
            name = "selectGlobalFeedSavedSearch" if global_feed else "selectSourceFeedSavedSearch"
            result = self.db.execute(query("feed_saved_search", name), {"sourceId": 8})
            self.assertEqual([r[0] for r in result], expected)
            lookup = {"source": 8, "global": global_feed, "savedSearch": None}
            self.assertEqual(self.db.execute(query("feed_saved_search", "findExisting"), lookup).fetchone(),
                             (7 if global_feed else 4,))

    def test_clearing_tags_preserves_titles_and_metadata(self):
        for table, first in [("search_metadata", "selectAll"), ("search_tags", "selectByMangaId"),
                             ("search_titles", "selectByMangaId")]:
            self.db.executescript(schema(table, first))
        self.db.execute("INSERT INTO search_metadata VALUES (1, NULL, '{}', NULL, 1)")
        self.db.execute(query("search_tags", "insert"), (1, None, "tag", 0))
        self.db.execute(query("search_titles", "insert"), (1, "alternate title", 1))
        self.db.execute(query("search_tags", "deleteAll"))
        self.assertEqual(self.db.execute("SELECT count(*) FROM search_tags").fetchone(), (0,))
        self.assertEqual(self.db.execute("SELECT title FROM search_titles").fetchone(), ("alternate title",))
        self.assertEqual(self.db.execute("SELECT manga_id FROM search_metadata").fetchone(), (1,))

    def test_gallery_snapshot_rollback_and_duplicate_alternative(self):
        self.db.executescript(schema("eh_favorites", "selectAll"))
        insert = query("eh_favorites", "insertEhFavorites")
        self.db.execute(insert, ("old", "1", "a", 0))
        alternative = {"gid": "1", "token": "a", "otherGid": "2", "otherToken": "b"}
        for _ in range(2):
            self.db.execute(query("eh_favorites", "addAlternative"), alternative)
        self.db.commit()
        with self.assertRaises(sqlite3.IntegrityError):
            with self.db:
                self.db.execute(query("eh_favorites", "deleteAll"))
                self.db.executemany(insert, [("new", "3", "b", 1)] * 2)
        self.assertEqual(self.db.execute(query("eh_favorites", "selectAll")).fetchall(),
                         [("1", "a", "old", 0, "2", "b")])

    def clear_flags(self, manga_id):
        for table in ("mangas", "chapters"):
            self.db.execute(query(table, "resetIsSyncingForManga"), {"mangaId": manga_id})

    # KMK -->
    def test_radar_review_detects_replaced_and_cleared_errors(self):
        self.db.executescript(schema("libraryUpdateError", "getAllErrors"))
        save = query("libraryUpdateError", "upsert")
        lookup = query("libraryUpdateError", "getErrorById")
        self.db.execute(save, {"mangaId": 9, "messageId": 1})
        reviewed = self.db.execute(query("libraryUpdateError", "getAllErrors")).fetchone()
        params = {"id": reviewed[0]}
        self.assertEqual(self.db.execute(lookup, params).fetchone(), reviewed)
        self.db.execute(save, {"mangaId": 9, "messageId": 2})
        updated = self.db.execute(lookup, params).fetchone()
        self.assertEqual(updated[:3], (reviewed[0], 9, 2))
        self.assertNotEqual(updated, reviewed)
        self.db.execute(query("libraryUpdateError", "deleteErrors").replace(":_ids", "(?)"), (reviewed[0],))
        self.assertIsNone(self.db.execute(lookup, params).fetchone())

    def test_late_refresh_can_only_dismiss_the_observed_failure(self):
        self.db.executescript(schema("libraryUpdateError", "getAllErrors"))
        write = query("libraryUpdateError", "upsert")
        clear = query("libraryUpdateError", "deleteAfterRefresh")
        read = query("libraryUpdateError", "getAllErrors")
        self.db.execute(write, {"mangaId": 1, "messageId": 10})
        snapshot = self.db.execute(read).fetchone()
        args = dict(zip(("id", "mangaId", "messageId", "lastUpdate"), snapshot))
        self.db.execute(write, {"mangaId": 1, "messageId": 20})
        self.assertEqual(self.db.execute(clear, args).rowcount, 0)
        self.db.execute("UPDATE libraryUpdateError SET message_id=10, last_update=:now", {"now": snapshot[3]+1})
        self.assertEqual(self.db.execute(clear, args).rowcount, 0)
        args["lastUpdate"] += 1
        self.assertEqual(self.db.execute(clear, dict(args, mangaId=2)).rowcount, 0)
        self.assertEqual(self.db.execute(clear, dict(args, id=999)).rowcount, 0)
        self.assertEqual(self.db.execute(clear, args).rowcount, 1)
        self.assertIsNone(self.db.execute(read).fetchone())

    def test_same_second_retry_and_return_to_previous_message_invalidate_review(self):
        self.db.executescript(schema("libraryUpdateError", "getAllErrors"))
        # Freeze the clock for all writes, including a repeated failure with identical text.
        self.db.create_function("strftime", 2, lambda fmt, when: "1800000000")
        save = query("libraryUpdateError", "upsert")
        clear = query("libraryUpdateError", "deleteAfterRefresh")
        read = query("libraryUpdateError", "getAllErrors")
        self.db.execute(save, {"mangaId": 1, "messageId": 10})
        original = self.db.execute(read).fetchone()
        stale = dict(zip(("id", "mangaId", "messageId", "lastUpdate"), original))
        for index, message in enumerate((10, 20, 10), 1):
            self.db.execute(save, {"mangaId": 1, "messageId": message})
            current = self.db.execute(read).fetchone()
            self.assertEqual(current, (original[0], 1, message, original[3] + index))
            self.assertEqual(self.db.execute(clear, stale).rowcount, 0)
        self.assertEqual(self.db.execute(clear, dict(stale, lastUpdate=current[3])).rowcount, 1)

    def test_error_snapshot_observes_only_requested_titles_across_batches(self):
        self.db.executescript(schema("libraryUpdateError", "getAllErrors"))
        self.db.executemany(query("libraryUpdateError", "upsert"),
                            ({"mangaId": i, "messageId": 7} for i in range(1, 2001)))
        selected = list(range(1, 1806, 2))
        sql = query("libraryUpdateError", "getSelectedErrors")
        snapshot = {}
        for offset in range(0, len(selected), 500):
            batch = selected[offset:offset + 500]
            cursor = self.db.execute(sql.replace(":mangaIds", "(" + ",".join("?" for _ in batch) + ")"), batch)
            snapshot.update({row[1]: row[0] for row in cursor})
        self.assertEqual(set(selected), set(snapshot))
        self.assertEqual(len(selected), len(set(snapshot.values())))

    def test_diagnostics_count_only_current_favorites_and_keep_missing_messages(self):
        self.db.executescript(schema("libraryUpdateError", "getAllErrors"))
        self.db.executescript(schema("libraryUpdateErrorMessage", "getAllErrorMessages"))
        self.db.execute("INSERT INTO libraryUpdateErrorMessage VALUES (1, 'old')")
        self.db.executemany(query("libraryUpdateError", "upsert"),
                            [{"mangaId": m, "messageId": 1} for m in (1, 2, 999)])
        read = query("libraryUpdateError", "diagnosticErrorCounts")
        self.assertEqual([("old", 2)], self.db.execute(read).fetchall())
        self.db.execute("UPDATE mangas SET favorite=0 WHERE _id=1")
        self.db.execute("DELETE FROM libraryUpdateErrorMessage")
        self.assertEqual([(None, 1)], self.db.execute(read).fetchall())

    def test_radar_reads_only_current_favorite_error(self):
        self.db.executescript(schema("libraryUpdateError", "getAllErrors"))
        self.db.executescript(schema("libraryUpdateErrorMessage", "getAllErrorMessages"))
        self.db.executemany("INSERT INTO libraryUpdateErrorMessage VALUES (?,?)", [(1, "old"), (2, "login")])
        write = query("libraryUpdateError", "upsert")
        read = query("libraryUpdateError", "getFavoriteErrorMessage").replace(":mangaId", "?")
        self.db.executemany(write, [{"mangaId": m, "messageId": msg} for m, msg in [(1, 1), (2, 1), (1, 2)]])
        self.assertEqual(self.db.execute(read, (1,)).fetchall(), [("login",)])
        self.assertEqual(self.db.execute(read, (2,)).fetchall(), [("old",)])
        self.db.execute("UPDATE mangas SET favorite=0 WHERE _id=1")
        self.assertIsNone(self.db.execute(read, (1,)).fetchone())
        self.db.execute("DELETE FROM libraryUpdateErrorMessage WHERE _id=1")
        self.assertIsNone(self.db.execute(read, (2,)).fetchone())

    def test_update_error_lookup_and_cleanup_are_limited_to_requested_titles(self):
        self.db.executescript(schema("libraryUpdateError", "getAllErrors"))
        for manga_id in (1, 2, 3):
            self.db.execute(query("libraryUpdateError", "insert"), {"mangaId": manga_id, "messageId": 10})
        lookup = query("libraryUpdateError", "getFirstMangaErrorId")
        self.assertIsNone(self.db.execute(lookup.replace(":mangaIds", "(?,?)"), (8, 9)).fetchone())
        error_id = self.db.execute(lookup.replace(":mangaIds", "(?)"), (2,)).fetchone()[0]
        self.assertEqual(self.db.execute(
            "SELECT manga_id FROM libraryUpdateError WHERE _id=?", (error_id,)
        ).fetchone(), (2,))
        # The actual indexed lookup finds one match even with unrelated or repeated IDs.
        selected = (2, 2, 3, 9)
        lookup_batch = lookup.replace(":mangaIds", "(?,?,?,?)")
        self.assertEqual(len(self.db.execute(lookup_batch, selected).fetchall()), 1)
        remove = query("libraryUpdateError", "deleteMangaErrors").replace(":mangaIds", "(?,?,?,?)")
        with self.db:
            self.db.execute(remove, selected)
        self.assertIsNone(self.db.execute(lookup_batch, selected).fetchone())
        self.assertEqual(self.db.execute("SELECT manga_id FROM libraryUpdateError").fetchall(), [(1,)])
    # KMK <--

    def test_chapter_refresh_transaction_rolls_back_delete_on_failed_insert(self):
        before = self.db.execute("SELECT * FROM chapters ORDER BY _id").fetchall()
        remove = query("chapters", "removeChaptersWithIds").replace(":chapterIds", "(?)")
        insert = query("chapters", "insert")
        args = dict(mangaId=999, url="/new", name="new", scanlator=None, read=0, bookmark=0,
                    lastPageRead=0, chapterNumber=2, sourceOrder=1, dateFetch=0, dateUpload=0,
                    version=1, memo=b'{}', bookmarkVersion=0)
        with self.assertRaisesRegex(sqlite3.IntegrityError, "FOREIGN KEY"):
            with self.db:
                self.db.execute(remove, (1,))
                self.db.execute(insert, args)
        self.assertEqual(self.db.execute("SELECT * FROM chapters ORDER BY _id").fetchall(), before)

    def test_restore_clears_only_affected_flags_and_future_reading_increments_version(self):
        self.clear_flags(1)
        for table in ("mangas", "chapters"):
            self.assertEqual(self.db.execute(f"SELECT is_syncing FROM {table} ORDER BY _id").fetchall(),
                             [(0,), (1,)])
        self.db.execute("UPDATE chapters SET last_page_read = 3 WHERE _id = 1")
        self.assertEqual(self.db.execute("SELECT version FROM chapters WHERE _id = 1").fetchone(), (8,))
        self.assertEqual(self.db.execute("SELECT version FROM mangas WHERE _id = 1").fetchone(), (8,))

    def test_sync_state_update_clears_scanlator_without_replacing_chapter_or_history(self):
        self.init_history()
        self.db.execute("UPDATE chapters SET scanlator='old', read=1, bookmark=1, last_page_read=9 WHERE _id=1")
        self.db.execute("INSERT INTO history(chapter_id,last_read,time_read) VALUES(1,100,20)")
        self.db.execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(1,'release-owner',100,20)")
        self.clear_flags(1)
        sql = query("chapters", "updateSyncChapterState")
        args = dict(name="release-b", scanlator=None, chapterNumber=2, read=0, bookmark=1,
                    lastPageRead=3, sourceOrder=5, dateUpload=200, version=8, memo=b'{"note":"kept"}',
                    chapterId=1, bookmarkVersion=5)
        self.db.execute(sql, args)
        self.assertEqual(self.db.execute(
            "SELECT _id,name,scanlator,chapter_number,read,bookmark,last_page_read,version FROM chapters WHERE _id=1"
        ).fetchone(), (1, "release-b", None, 2, 0, 1, 3, 8))
        self.assertEqual(self.db.execute(
            "SELECT source_order,date_upload,memo,is_syncing,bookmark_version FROM chapters WHERE _id=1"
        ).fetchone(), (5, 200, b'{"note":"kept"}', 1, 5))
        self.assertEqual(self.db.execute("SELECT version FROM mangas WHERE _id=1").fetchone(), (7,))
        self.assertEqual(self.db.execute("SELECT chapter_id,session_id FROM reading_sessions").fetchall(),
                         [(1, "release-owner")])
        self.assertEqual(self.db.execute("SELECT chapter_id,last_read,time_read FROM history").fetchall(),
                         [(1, 100, 20)])

    def test_remote_removal_updates_only_library_state(self):
        self.db.execute(query("mangas", "applySyncedFavoriteRemoval"), {"mangaId": 1})
        self.db.execute(query("mangas", "setFavoriteModifiedAt"), {"mangaId": 1, "favoriteModifiedAt": 123})
        self.db.execute(query("mangas", "resetIsSyncingForManga"), {"mangaId": 1})
        self.assertEqual(self.db.execute(
            "SELECT favorite, favorite_modified_at, version, is_syncing, notes FROM mangas WHERE _id = 1"
        ).fetchone(), (0, 123, 7, 0, "keep"))

    def test_favorite_without_timestamp_is_in_sync_snapshot(self):
        rows = self.db.execute(query("mangas", "getMangasForSync").replace(":includeRead", "0")).fetchall()
        self.assertEqual(len(rows), 2)

    def test_identity_lookup_counts_duplicate_rows(self):
        self.db.execute("UPDATE mangas SET url = '/fixture/1' WHERE _id = 2")
        result = self.db.execute(query("mangas", "countMangaByUrlAndSource"),
                                 {"url": "/fixture/1", "source": 1}).fetchone()
        self.assertEqual(result, (2,))

    def test_batched_sync_identity_excludes_cache_and_preserves_ambiguity(self):
        self.db.execute("UPDATE mangas SET url='/fixture/1' WHERE _id=2")
        self.db.execute("""INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,
                        viewer,chapter_flags,cover_last_modified,date_added)
                        VALUES(3,2,'/fixture/1','fixture',0,0,0,0,0,0,0),
                              (4,1,'/unrelated','fixture',0,0,0,0,0,0,0)""")
        sql = query("mangas", "getSyncMangasBySourceAndUrls").replace(":source", "?").replace(":urls", "(?,?)")
        rows = self.db.execute(sql, (1, "/fixture/1", "/absent")).fetchall()
        expected = self.db.execute(query("mangas", "getAllByUrlAndSource"),
                                   {"source": 1, "url": "/fixture/1"}).fetchall()
        self.assertCountEqual(rows, expected)
        self.assertEqual(len(rows), 2)
        self.assertEqual(len(self.db.execute(sql, (2, "/fixture/1", "/absent")).fetchall()), 1)

    def test_portable_owner_batch_rejects_duplicates_even_outside_requested_ids(self):
        self.db.execute("UPDATE mangas SET url='/fixture/1' WHERE _id=2")
        sql = query("mangas", "getPortableMangasByIds").replace(":ids", "(?)")
        self.assertEqual(self.db.execute(sql, (1,)).fetchall(), [])
        self.db.execute("UPDATE mangas SET source=2 WHERE _id=2")
        self.assertEqual(len(self.db.execute(sql, (1,)).fetchall()), 1)
        self.db.execute("UPDATE mangas SET url='' WHERE _id=1")
        self.assertEqual(self.db.execute(sql, (1,)).fetchall(), [])
        self.assertEqual(self.db.execute(sql, (999,)).fetchall(), [])

    def test_portable_bookmark_projection_rejects_duplicate_siblings_and_missing_ids(self):
        sql = query("chapters", "getPortableBookmarkChapterIdentities").replace(":chapterIds", "(?,?)")
        self.db.execute("UPDATE chapters SET scanlator='Team' WHERE _id=1")
        self.assertCountEqual(self.db.execute(sql, (1, 2)).fetchall(),
                              [(1, 1, '/chapter', 'Team'), (2, 2, '/chapter', None)])
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload)
                        VALUES(3,1,'/chapter','fixture',0,0,0,2,2,0,0)""")
        self.assertEqual(self.db.execute(sql, (1, 2)).fetchall(), [(2, 2, '/chapter', None)])
        self.db.execute("UPDATE chapters SET url='' WHERE _id=2")
        self.assertEqual(self.db.execute(sql, (2, 999)).fetchall(), [])

    def test_portable_identity_lookup_returns_all_exact_matches(self):
        sql = query("mangas", "getAllByUrlAndSource")
        args = {"url": "/fixture/1", "source": 1}
        self.assertEqual(len(self.db.execute(sql, args).fetchall()), 1)
        self.db.execute("UPDATE mangas SET url = '/fixture/1', favorite = 0 WHERE _id = 2")
        self.assertEqual(len(self.db.execute(sql, args).fetchall()), 2)
        self.db.execute("UPDATE mangas SET source = 2 WHERE _id = 2")
        self.assertEqual(len(self.db.execute(sql, args).fetchall()), 1)
        self.assertEqual(self.db.execute(sql, {"url": "/absent", "source": 1}).fetchall(), [])

    def test_sync_chapter_projection_matches_unfiltered_identity_and_progress(self):
        self.db.execute("CREATE TABLE excluded_scanlators(manga_id INTEGER, scanlator TEXT)")
        self.db.execute("UPDATE chapters SET scanlator='fixture', read=1, bookmark=1, last_page_read=9 WHERE _id=1")
        self.db.execute("INSERT INTO excluded_scanlators VALUES(1,'fixture')")
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload,version)
                        VALUES(3,1,'/chapter','duplicate',0,0,2,1,2,0,0,8)""")
        old = query("chapters", "getChaptersByMangaId")
        new = query("chapters", "getSyncChapterComparisonByMangaId")
        for manga_id in (1, 2, 99):
            cursor = self.db.execute(old, {"mangaId": manga_id, "applyFilter": 0,
                                           "bookmarkUnmask": 0, "bookmarkMask": 0})
            names = [column[0] for column in cursor.description]
            columns = [names.index(name) for name in (
                "url", "name", "scanlator", "chapter_number", "version", "read", "bookmark", "last_page_read",
                "date_upload", "bookmark_version"
            )]
            expected = sorted(tuple(row[i] for i in columns) for row in cursor.fetchall())
            actual = sorted(self.db.execute(new, {"mangaId": manga_id}).fetchall())
            self.assertEqual(actual, expected)
        self.assertEqual(len(self.db.execute(new, {"mangaId": 1}).fetchall()), 2)

    def test_chapter_filter_does_not_multiply_unfiltered_rows(self):
        self.db.executescript(schema("excluded_scanlators", "insert"))
        self.db.execute("UPDATE chapters SET scanlator = 'fixture-team' WHERE _id = 1")
        self.db.executemany("INSERT INTO excluded_scanlators VALUES (?, ?)",
                            [(1, "fixture-team"), (1, "fixture-team")])
        args = {"mangaId": 1, "applyFilter": 0, "bookmarkUnmask": 0, "bookmarkMask": 0}
        sql = query("chapters", "getChaptersByMangaId")
        self.assertEqual(len(self.db.execute(sql, args).fetchall()), 1)
        args["applyFilter"] = 1
        self.assertEqual(self.db.execute(sql, args).fetchall(), [])

    def test_merged_chapter_filter_uses_parent_exclusions_without_duplicates(self):
        self.db.executescript(schema("excluded_scanlators", "insert"))
        self.db.executescript(schema("merged", "selectByMergeId"))
        self.db.execute("UPDATE chapters SET scanlator = 'fixture-team' WHERE _id = 1")
        self.db.execute("""INSERT INTO merged(info_manga, get_chapter_updates,
                        chapter_sort_mode, chapter_priority, download_chapters,
                        merge_id, merge_url, manga_id, manga_url, manga_source)
                        VALUES(1, 1, 0, 0, 1, 2, '/merged', 1, '/fixture/1', 1)""")
        self.db.executemany("INSERT INTO excluded_scanlators VALUES (?, ?)",
                            [(2, "fixture-team"), (2, "fixture-team")])
        args = {"mangaId": 2, "applyFilter": 0, "bookmarkUnmask": 0, "bookmarkMask": 0}
        sql = query("chapters", "getMergedChaptersByMangaId")
        self.assertEqual(len(self.db.execute(sql, args).fetchall()), 1)
        args["applyFilter"] = 1
        self.assertEqual(self.db.execute(sql, args).fetchall(), [])

    def init_history(self):
        self.db.executescript(schema("history", "getHistoryByMangaId"))
        migration = ROOT / "data/src/main/sqldelight/tachiyomi/migrations/49.sqm"
        self.db.executescript(migration.read_text(encoding="utf-8"))

    # KMK -->
    def reset_query(self, name, **values):
        sql = query("history", name)
        for key in ("historyIds", "chapterIds", "mangaIds"):
            if key in values:
                ids = values.pop(key)
                sql = sql.replace(":" + key, "(" + ",".join(str(int(i)) for i in ids) + ")")
        return self.db.execute(sql, values)

    def cutoffs(self, *ids):
        return dict(self.reset_query("getHistoryResetAtByChapterIds", chapterIds=ids))

    def global_clear(self, at):
        for name in ("markGlobalHistoryReset", "pruneChapterHistoryResets", "pruneMangaHistoryResets"):
            self.reset_query(name, resetAtMillis=at)
        self.reset_query("removeAllHistory")

    def test_reset_migration_preserves_legacy_rows_and_matches_new_schema(self):
        migration = (ROOT / "data/src/main/sqldelight/tachiyomi/migrations/51.sqm").read_text(encoding="utf-8")
        self.assertIn(migration, (SQL / "history.sq").read_text(encoding="utf-8"))
        self.db.executescript(schema("history", "getHistoryByMangaId").replace(migration, ""))
        self.db.executescript((ROOT / "data/src/main/sqldelight/tachiyomi/migrations/49.sqm").read_text())
        self.db.execute("INSERT INTO history VALUES(11,1,0,30),(12,2,200,40)")
        self.db.execute("INSERT INTO reading_sessions VALUES(1,2,'old',200,40)")
        self.db.executescript(migration)
        self.assertEqual(self.cutoffs(1, 2), {1: 0, 2: 0})
        self.assertEqual(self.db.execute("SELECT * FROM history ORDER BY _id").fetchall(), [(11, 1, 0, 30), (12, 2, 200, 40)])
        self.assertEqual(self.reset_query("getAllReadingSessions").fetchall(), [(2, "old", 200, 40)])
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_local_reset_scopes_cover_late_arrivals_and_do_not_export_or_move_backwards(self):
        self.init_history()
        self.db.execute("INSERT INTO history VALUES(11,1,100,20),(12,2,200,40)")
        self.db.execute("INSERT INTO reading_sessions VALUES(1,1,'a',100,20),(2,2,'b',200,40)")
        self.reset_query("markHistoryResetByIds", historyIds=[11, 11, 999], resetAtMillis=400)
        self.reset_query("resetHistoryByIds", historyIds=[11])
        self.reset_query("markHistoryResetByIds", historyIds=[11], resetAtMillis=200)
        self.assertEqual(self.reset_query("getGlobalHistoryResetAt").fetchone(), (0,))
        self.assertEqual(self.cutoffs(1, 2), {1: 400, 2: 0})
        self.assertEqual(self.reset_query("getChapterHistoryResetAt", mangaIds=[1, 2]).fetchall(),
                         [(1, 1, "/chapter", 400)])
        self.assertEqual(self.reset_query("getSyncHistoryByMangaIds", mangaIds=[1, 2]).fetchall(),
                         [(1, 1, "/chapter", 0, 20), (2, 2, "/chapter", 200, 40)])
        self.assertEqual(self.reset_query("getAllReadingSessions").fetchall(), [(2, "b", 200, 40)])
        self.reset_query("markHistoryResetByMangaIds", mangaIds=[1, 999], resetAtMillis=500)
        self.reset_query("resetHistoryByMangaIds", mangaIds=[1])
        self.reset_query("markHistoryResetByMangaIds", mangaIds=[1], resetAtMillis=300)
        self.assertEqual(self.reset_query("getMangaHistoryResetAt", mangaIds=[1, 2]).fetchall(), [(1, 500)])
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload)
                        VALUES(3,1,'/late','new',0,0,0,1,1,0,0)""")
        self.assertEqual(self.cutoffs(1, 2, 3), {1: 500, 2: 0, 3: 500})
        self.global_clear(450)
        self.assertEqual(self.cutoffs(1, 2, 3), {1: 500, 2: 450, 3: 500})
        self.global_clear(600)
        self.global_clear(550)
        self.assertEqual(self.reset_query("getMangaHistoryResetAt", mangaIds=[1, 2]).fetchall(), [])
        self.assertEqual(self.reset_query("getChapterHistoryResetAt", mangaIds=[1, 2]).fetchall(), [])
        self.assertEqual(self.reset_query("getSyncHistoryByMangaIds", mangaIds=[1, 2]).fetchall(), [])
        self.assertEqual(self.reset_query("getAllReadingSessions").fetchall(), [])
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload)
                        VALUES(4,2,'/after','new',0,0,0,1,1,0,0)""")
        self.reset_query("markHistoryResetByMangaIds", mangaIds=[1], resetAtMillis=700)
        self.assertEqual(self.cutoffs(1, 2, 3, 4), {1: 700, 2: 600, 3: 700, 4: 600})
        self.reset_query("restoreHistorySnapshot", chapterId=4, readAt=100, durationMillis=10)
        self.reset_query("upsert", chapterId=4, readAt=800, time_read=7)
        self.assertEqual(self.cutoffs(4), {4: 600})
        self.assertEqual(self.db.execute("SELECT last_read,time_read FROM history").fetchall(), [(800, 17)])

    def test_reset_rollback_restores_previous_cutoffs_and_sessions(self):
        self.init_history()
        self.db.execute("INSERT INTO history VALUES(11,1,100,20)")
        self.db.execute("INSERT INTO reading_sessions VALUES(1,1,'a',100,20)")
        self.reset_query("markHistoryResetByMangaIds", mangaIds=[1], resetAtMillis=50)
        self.db.commit()
        with self.assertRaises(sqlite3.IntegrityError), self.db:
            self.reset_query("markHistoryResetByIds", historyIds=[11], resetAtMillis=300)
            self.reset_query("resetHistoryByIds", historyIds=[11])
            self.assertEqual(self.cutoffs(1), {1: 300})
            self.assertEqual(self.reset_query("getAllReadingSessions").fetchall(), [])
            self.reset_query("markGlobalHistoryReset", resetAtMillis=-1)
        self.assertEqual(self.cutoffs(1), {1: 50})
        self.db.execute("""CREATE TRIGGER stop_clear BEFORE DELETE ON history
                         BEGIN SELECT RAISE(ABORT, 'clear refused'); END""")
        with self.assertRaisesRegex(sqlite3.IntegrityError, "clear refused"), self.db:
            self.global_clear(500)
        self.assertEqual(self.cutoffs(1, 2), {1: 50, 2: 0})
        self.assertEqual(self.reset_query("getAllReadingSessions").fetchall(), [(1, "a", 100, 20)])

    def test_reset_follows_relink_after_history_pruning_but_never_reused_ids(self):
        self.init_history()
        self.db.execute("INSERT INTO history VALUES(11,1,100,20)")
        self.reset_query("markHistoryResetByIds", historyIds=[11], resetAtMillis=300)
        self.reset_query("resetHistoryByIds", historyIds=[11])
        self.reset_query("removeResettedHistory")
        self.assertEqual(self.reset_query("getHistoryChapterIdsForRefresh", chapterIds=[1, 2]).fetchall(), [(1,)])
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload)
                        VALUES(3,1,'/replacement','new',0,0,0,1,1,0,0)""")
        self.reset_query("moveResetForChapterRelink", oldChapterId=1, newChapterId=3)
        self.db.execute("DELETE FROM chapters WHERE _id=1")
        self.assertEqual(self.cutoffs(2, 3), {2: 0, 3: 300})
        self.reset_query("markHistoryResetByMangaIds", mangaIds=[1], resetAtMillis=400)
        self.db.execute("DELETE FROM mangas WHERE _id=1")
        self.assertEqual(self.reset_query("getMangaHistoryResetAt", mangaIds=[1]).fetchall(), [])
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload)
                        VALUES(3,2,'/unrelated','new',0,0,0,1,1,0,0)""")
        self.assertEqual(self.cutoffs(3), {3: 0})
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])
    # KMK <--

    def test_batch_backup_chapters_and_owners_match_unfiltered_reads(self):
        self.db.executescript(schema("excluded_scanlators", "insert"))
        self.db.execute("UPDATE chapters SET scanlator='fixture', bookmark=1 WHERE _id=1")
        self.db.execute("INSERT INTO excluded_scanlators VALUES(1,'fixture')")
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload)
                        VALUES(3,1,'/chapter','duplicate',1,0,5,2,2,0,0)""")
        chapters = query("chapters", "getBackupChaptersByMangaIds").replace(":mangaIds", "(?,?)")
        owners = query("mangas", "getBackupMangasByIds").replace(":ids", "(?,?)")
        expected_chapters = []
        expected_owners = []
        for manga_id in (1, 2):
            expected_chapters.extend(self.db.execute(query("chapters", "getChaptersByMangaId"),
                                     dict(mangaId=manga_id, applyFilter=0, bookmarkUnmask=1, bookmarkMask=2)).fetchall())
            expected_owners.extend(self.db.execute(query("mangas", "getMangaById"), {"id": manga_id}).fetchall())
        self.assertCountEqual(self.db.execute(chapters, (1, 2)).fetchall(), expected_chapters)
        self.assertCountEqual(self.db.execute(owners, (1, 2)).fetchall(), expected_owners)
        self.assertEqual(self.db.execute(owners, (1, 999)).fetchall(), expected_owners[:1])

    def test_batch_backup_category_orders_and_scanlators_keep_owner_and_duplicates(self):
        self.db.executescript(schema("categories", "getCategory"))
        self.db.executescript(schema("mangas_categories", "insert"))
        self.db.executescript(schema("excluded_scanlators", "insert"))
        self.db.execute("INSERT INTO categories(_id,name,sort,flags,manga_order) VALUES(1,'a',7,0,''),(2,'b',7,0,'')")
        self.db.executemany("INSERT INTO mangas_categories(manga_id,category_id) VALUES(?,?)",
                            [(1, 0), (1, 1), (1, 2), (2, 2)])
        self.db.executemany("INSERT INTO excluded_scanlators VALUES(?,?)",
                            [(1, 'a'), (1, 'a'), (2, 'b')])
        categories = query("categories", "getBackupCategoryOrdersByMangaIds").replace(":mangaIds", "(?,?)")
        scanlators = query("excluded_scanlators", "getBackupExcludedScanlatorsByMangaIds").replace(":mangaIds", "(?,?)")
        self.assertEqual(self.db.execute(categories, (1, 2)).fetchall(), [(1, 7), (1, 7), (2, 7)])
        self.assertEqual(self.db.execute(scanlators, (1, 2)).fetchall(), [(1, 'a'), (1, 'a'), (2, 'b')])

    def test_history_export_keeps_manga_identity_when_urls_overlap(self):
        self.init_history()
        self.db.executemany("INSERT INTO history(chapter_id,last_read,time_read) VALUES(?,?,?)",
                            [(1, 100, 10), (2, 200, 20)])
        self.assertEqual(self.db.execute(query("history", "getBackupHistoryByMangaId"),
                                        {"mangaId": 1}).fetchall(), [(1, "/chapter", 100, 10)])

    def test_chapter_relink_preserves_history_and_session_ids(self):
        self.init_history()
        self.db.execute("INSERT INTO history(chapter_id,last_read,time_read) VALUES(1,100,50)")
        self.db.execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(1,'old',100,20)")
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload)
                        VALUES(3,1,'/replacement','fixture',0,0,0,1,1,0,1)""")
        args = {"newChapterId": 3, "oldChapterId": 1}
        self.db.execute(query("history", "copyHistoryForChapterRelink"), args)
        self.db.execute(query("history", "moveSessionsForChapterRelink"), args)
        self.db.execute("DELETE FROM chapters WHERE _id=1")
        self.assertEqual(self.db.execute("SELECT chapter_id,last_read,time_read FROM history").fetchall(), [(3, 100, 50)])
        self.assertEqual(self.db.execute("SELECT chapter_id,session_id,ended_at_millis,duration_millis FROM reading_sessions").fetchall(),
                         [(3, "old", 100, 20)])
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_chapter_relink_preserves_reset_and_null_without_synthetic_history(self):
        self.init_history()
        args = {"newChapterId": 2, "oldChapterId": 1}
        self.db.execute(query("history", "copyHistoryForChapterRelink"), args)
        self.db.execute(query("history", "moveSessionsForChapterRelink"), args)
        self.assertEqual(self.db.execute("SELECT count(*) FROM history").fetchone(), (0,))
        for read_at in (None, 0):
            self.db.execute("DELETE FROM history")
            self.db.execute("INSERT INTO history(chapter_id,last_read,time_read) VALUES(1,?,50)", (read_at,))
            self.db.execute(query("history", "copyHistoryForChapterRelink"), args)
            self.assertEqual(self.db.execute("SELECT last_read,time_read FROM history WHERE chapter_id=2").fetchone(),
                             (read_at, 50))

    def test_chapter_relink_conflicting_target_rolls_back_without_losing_old_history(self):
        self.init_history()
        self.db.executemany("INSERT INTO history(chapter_id,last_read,time_read) VALUES(?,?,?)",
                            [(1, 100, 50), (2, 200, 20)])
        self.db.commit()
        with self.assertRaises(sqlite3.IntegrityError):
            with self.db:
                self.db.execute(query("history", "copyHistoryForChapterRelink"),
                                {"newChapterId": 2, "oldChapterId": 1})
        self.assertEqual(self.db.execute("SELECT chapter_id,last_read,time_read FROM history ORDER BY chapter_id").fetchall(),
                         [(1, 100, 50), (2, 200, 20)])

    def test_history_snapshot_restore_is_idempotent(self):
        self.init_history()
        sql = query("history", "restoreHistorySnapshot")
        for _ in range(2):
            self.db.execute(sql, {"chapterId": 1, "readAt": 100, "durationMillis": 30})
        self.db.execute(sql, {"chapterId": 1, "readAt": 80, "durationMillis": 10})
        self.assertEqual(self.db.execute("SELECT last_read,time_read FROM history").fetchall(), [(100, 30)])

    def test_history_restore_unchanged_positive_snapshot_does_not_write(self):
        self.init_history()
        self.db.executescript("""
            CREATE TABLE history_write_count(n INTEGER);
            INSERT INTO history_write_count VALUES(0);
            CREATE TRIGGER count_history_writes AFTER UPDATE ON history
            BEGIN UPDATE history_write_count SET n=n+1; END;
        """)
        sql = query("history", "restoreHistorySnapshot")
        for read_at, duration in [(100, 30), (100, 30), (80, 10), (100, 40)]:
            self.db.execute(sql, {"chapterId": 1, "readAt": read_at, "durationMillis": duration})
        self.assertEqual(self.db.execute("SELECT n FROM history_write_count").fetchone(), (1,))
        self.assertEqual(self.db.execute("SELECT last_read,time_read FROM history").fetchone(), (100, 40))

    def test_history_snapshot_zero_reset_keeps_existing_session_cleanup(self):
        self.init_history()
        sql = query("history", "restoreHistorySnapshot")
        args = {"chapterId": 1, "readAt": 0, "durationMillis": 20}
        self.db.execute(sql, args)
        self.db.execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(1,'fixture',100,20)")
        self.db.execute(sql, args)
        self.assertEqual(self.db.execute("SELECT count(*) FROM reading_sessions").fetchone(), (0,))
        self.assertEqual(self.db.execute("SELECT last_read,time_read FROM history").fetchone(), (0, 20))

    def test_batched_history_identity_preserves_duplicates_and_title_scope(self):
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload)
                        VALUES(3,1,'/chapter','fixture',0,0,0,2,2,0,0)""")
        sql = query("chapters", "getHistoryChapterIdsByMangaAndUrls").replace(":mangaId", "?").replace(":urls", "(?,?)")
        self.assertCountEqual(self.db.execute(sql, (1, "/chapter", "/missing")).fetchall(),
                              [(1, "/chapter"), (3, "/chapter")])
        self.assertEqual(self.db.execute(sql, (2, "/chapter", "/missing")).fetchall(), [(2, "/chapter")])

    def test_history_reset_and_delete_remove_sessions(self):
        self.init_history()
        self.db.execute("INSERT INTO history(chapter_id,last_read,time_read) VALUES(1,100,20)")
        self.db.execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(1,'a',100,20)")
        self.db.execute("UPDATE history SET last_read=0 WHERE chapter_id=1")
        self.assertEqual(self.db.execute("SELECT count(*) FROM reading_sessions").fetchone(), (0,))
        self.assertEqual(self.db.execute("SELECT time_read FROM history").fetchone(), (20,))
        self.db.execute("UPDATE history SET last_read=200 WHERE chapter_id=1")
        self.db.execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(1,'b',200,30)")
        self.db.execute("DELETE FROM history WHERE chapter_id=1")
        self.assertEqual(self.db.execute("SELECT count(*) FROM reading_sessions").fetchone(), (0,))

    def test_sync_history_and_sessions_observe_changes_without_manga_version(self):
        self.init_history()
        self.clear_flags(1)
        history = query("mangas", "getSyncHistoryState").replace(":includeRead", "0")
        sessions = query("mangas", "getSyncReadingSessionState").replace(":includeRead", "0")
        self.assertEqual(self.db.execute(history).fetchall(), [])
        self.db.execute("INSERT INTO history(chapter_id,last_read,time_read) VALUES(1,100,20)")
        self.assertEqual(self.db.execute(history).fetchall(), [(1, 1, "/chapter", 100, 20)])
        self.db.execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(1,'a',100,20)")
        self.assertEqual(self.db.execute(sessions).fetchall(), [(1, 1, "a", 100, 20)])
        self.db.execute("UPDATE history SET last_read=0 WHERE chapter_id=1")
        self.assertEqual(self.db.execute(sessions).fetchall(), [])
        self.assertEqual(self.db.execute(history).fetchall(), [(1, 1, "/chapter", 0, 20)])
        self.assertEqual(self.db.execute("SELECT version FROM mangas WHERE _id=1").fetchone(), (7,))

    # KMK -->
    def init_sync_links(self):
        self.db.executescript(schema("categories", "getCategory"))
        self.db.executescript(schema("mangas_categories", "insert"))
        self.db.executescript(schema("manga_sync", "delete"))
        self.db.executemany("INSERT INTO categories(_id,name,sort,flags,manga_order) VALUES(?,'fixture',?,0,'')",
                            [(3, 25), (4, 11)])
        self.db.execute("INSERT INTO mangas_categories(manga_id,category_id) VALUES(1,3)")
        self.db.execute("""INSERT INTO manga_sync(manga_id,sync_id,remote_id,library_id,title,
                        last_chapter_read,total_chapters,status,score,remote_url,start_date,finish_date)
                        VALUES(1,1,42,10,'fixture',3,0,0,0,'fixture',0,0)""")
        self.db.commit()

    def link_rows(self, name):
        return self.db.execute(query("sync_links", name).replace(":mangaIds", "(2,1)")).fetchall()

    def identify_legacy_fixtures(self):
        # UUID.nameUUIDFromBytes("TakimiSU:legacy-category:fixture".toByteArray()) without hyphens.
        key = "de139638332e3f1e91cd407b2a278f80"
        for category_id, name in self.db.execute(query("category_identity", "getLegacyCategories")).fetchall():
            self.assertEqual(name, "fixture")
            self.db.execute(query("category_identity", "claimLegacyIdentity"), dict(syncKey=key, categoryId=category_id))
            self.db.execute(query("category_identity", "ensureIdentity"), dict(categoryId=category_id))
        return key

    def test_category_identity_migration_keys_keep_local_memberships_and_match_new_schema(self):
        self.init_sync_links()
        reserve = "SELECT last_deleted_id FROM category_id_reservation"
        # Recreate the v57 layout. System, unrelated and duplicate-name categories coexist.
        self.db.executescript("DROP TRIGGER reserve_deleted_category_id; DROP TABLE category_id_reservation;")
        migration = (SQL.parent / "migrations/57.sqm").read_text(encoding="utf-8")
        self.db.executescript("BEGIN;\n" + migration + "\nCOMMIT;")
        objects = """SELECT type,name,sql FROM sqlite_master
            WHERE tbl_name IN ('category_id_reservation','category_identity') OR name='reserve_deleted_category_id'
            ORDER BY name"""
        migrated = self.db.execute(objects).fetchall()
        self.assertEqual(self.db.execute(query("category_identity", "getIdentities")).fetchall(), [])
        key = self.identify_legacy_fixtures()
        identities = self.db.execute(query("category_identity", "getLiveIdentities")).fetchall()
        self.assertEqual([(i, v) for _, i, v in identities], [(3, 1), (4, 1)])
        self.assertEqual(identities[0][0], key)
        self.assertNotEqual(identities[0][0], identities[1][0])
        for key, _, _ in identities:
            self.assertRegex(key, r"^[0-9a-f]{32}$")
        self.assertEqual(self.db.execute(reserve).fetchone(), (0,))
        self.assertEqual(self.db.execute("SELECT manga_id,category_id FROM mangas_categories").fetchall(), [(1, 3)])
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])
        before = self.db.total_changes
        self.identify_legacy_fixtures()
        self.assertEqual(self.db.total_changes, before)
        self.assertEqual(self.db.execute(query("category_identity", "getIdentities")).fetchall(), sorted(identities))
        fresh = sqlite3.connect(":memory:")
        self.addCleanup(fresh.close)
        fresh.executescript(schema("categories", "getCategory"))
        fresh.executescript(schema("category_identity", "getIdentities"))
        self.assertEqual(fresh.execute(objects).fetchall(), migrated)

    def test_category_local_edit_only_assigns_its_own_key(self):
        self.init_sync_links()
        self.db.executescript(schema("category_identity", "getIdentities"))
        ensure = query("category_identity", "ensureIdentity")
        live = query("category_identity", "getLiveIdentities")
        before = self.db.total_changes
        for category_id in (0, 3, 3, 999):
            self.db.execute(ensure, dict(categoryId=category_id))
        self.assertEqual(self.db.total_changes - before, 1)
        (key, owner, revision), = self.db.execute(live).fetchall()
        self.assertEqual((owner, revision), (3, 1))
        legacy = self.identify_legacy_fixtures()
        first, second = self.db.execute(live).fetchall()
        self.assertEqual(first, (key, owner, revision))
        self.assertNotEqual(key, legacy)
        self.assertEqual(second, (legacy, 4, 1))

    def test_legacy_name_never_steals_its_deleted_key(self):
        self.init_sync_links()
        self.db.executescript(schema("category_identity", "getIdentities"))
        legacy = self.identify_legacy_fixtures()
        self.db.execute(query("category_identity", "advanceIdentity"), {"categoryId": 3})
        self.db.execute(query("categories", "delete"), {"categoryId": 3})
        self.db.execute(query("categories", "insert"), dict(name="fixture", order=9, flags=0, hidden=0))
        self.identify_legacy_fixtures()
        rows = self.db.execute(query("category_identity", "getIdentities")).fetchall()
        self.assertIn((legacy, None, 2), rows)
        self.assertEqual(sorted(owner for key, owner, _ in rows if key != legacy), [4, 5])

    def test_category_rename_removal_and_recreation_keep_different_owners(self):
        self.init_sync_links()
        self.db.executescript(schema("category_identity", "getIdentities"))
        live = query("category_identity", "getLiveIdentities")
        all_rows = query("category_identity", "getIdentities")
        advance = query("category_identity", "advanceIdentity")
        remove = query("categories", "delete")
        insert = query("categories", "insert")
        self.identify_legacy_fixtures()
        untouched, (old, _, _) = self.db.execute(live).fetchall()
        self.db.execute(advance, {"categoryId": 4})
        self.db.execute(query("categories", "update"), dict(categoryId=4, name="New", order=None, flags=None, hidden=None))
        self.assertEqual(self.db.execute(live).fetchall(), [untouched, (old, 4, 2)])
        self.db.execute(query("categories", "update"), dict(categoryId=4, name=None, order=8, flags=1, hidden=1))
        self.db.execute(query("category_identity", "renameCategory"), dict(categoryId=4, name="Synced"))
        self.assertEqual(self.db.execute(live).fetchall(), [untouched, (old, 4, 2)])
        self.assertEqual(self.db.execute(query("categories", "getCategory"), dict(id=4)).fetchone(), (4, "Synced", 8, 1, 1))
        for _ in range(2):
            self.db.execute(advance, {"categoryId": 4})
            self.db.execute(remove, {"categoryId": 4})
        self.assertEqual(self.db.execute(live).fetchall(), [untouched])
        self.assertEqual(self.db.execute(all_rows).fetchall(), sorted([untouched, (old, None, 3)]))
        # Removing a lower ID must not allow the old default-shelf preference to resolve again.
        self.db.execute(remove, {"categoryId": 3})
        self.db.execute(insert, dict(name="Synced", order=8, flags=2, hidden=0))
        owner = self.db.execute(query("categories", "selectLastInsertedRowId")).fetchone()[0]
        self.assertEqual(owner, 5)
        self.db.execute(query("category_identity", "ensureIdentity"), dict(categoryId=owner))
        (new, local, version), = self.db.execute(live).fetchall()
        self.assertEqual((local, version), (5, 1))
        self.assertNotEqual(new, old)
        self.assertIn((old, None, 3), self.db.execute(all_rows).fetchall())
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_category_restore_specific_identity_constraints_and_rollback(self):
        self.init_sync_links()
        self.db.executescript(schema("category_identity", "getIdentities"))
        put = query("category_identity", "putIdentity")
        rows = query("category_identity", "getIdentities")
        initial = dict(syncKey="a" * 32, categoryId=3, revision=6)
        self.db.execute(put, initial)
        self.db.execute(put, dict(initial, syncKey="b" * 32, categoryId=None, revision=10))
        self.db.commit()
        original = self.db.execute(rows).fetchall()
        before = self.db.total_changes
        for key, owner, version in original:
            self.db.execute(put, dict(syncKey=key, categoryId=owner, revision=version))
        self.assertEqual(self.db.total_changes, before)
        for spec in [dict(syncKey=""), dict(syncKey="z" * 32), dict(categoryId=0),
                     dict(categoryId=111), dict(syncKey="c" * 32), dict(revision=0), dict(revision=2**63-1)]:
            with self.assertRaises(sqlite3.IntegrityError):
                self.db.execute(put, dict(initial, **spec))
        self.db.rollback()
        # Simulate failed category restore after a deletion and a second identity update.
        with self.assertRaises(sqlite3.IntegrityError), self.db:
            self.db.execute(query("categories", "delete"), {"categoryId": 3})
            self.db.execute(put, dict(initial, categoryId=None, revision=7))
            self.db.execute(put, dict(initial, syncKey="b" * 32, categoryId=4, revision=11))
            self.db.execute(put, dict(initial, syncKey="d" * 32, categoryId=4))
        self.assertEqual(self.db.execute(rows).fetchall(), original)
        self.assertEqual(self.db.execute("SELECT category_id FROM mangas_categories").fetchall(), [(3,)])
        self.assertEqual(self.db.execute("SELECT last_deleted_id FROM category_id_reservation").fetchone(), (0,))
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_link_migrations_keep_legacy_and_v56_revisions_and_match_fresh_schema(self):
        self.init_sync_links()
        migration = (SQL.parent / "migrations/55.sqm").read_text(encoding="utf-8")
        objects = "SELECT name,sql FROM sqlite_master WHERE tbl_name IN ('category_link_state','track_link_state') ORDER BY name"
        changes = self.db.total_changes
        self.db.executescript("BEGIN;\n" + migration + "\nCOMMIT;")
        self.assertEqual(self.db.total_changes, changes)
        self.assertEqual(self.link_rows("getTrackLinks"), [])
        self.assertEqual(self.link_rows("getCategoryLinks"), [])
        self.assertEqual(self.db.execute(query("sync_links", "getCurrentTrackBinding"), dict(mangaId=1, syncId=1)).fetchone(), (42,))
        self.assertEqual(self.db.execute("SELECT category_id FROM mangas_categories").fetchall(), [(3,)])
        # v56 stored a single revision per service. Keep live and removed records as-is.
        self.db.execute("INSERT INTO category_link_state VALUES(1,3,8,0)")
        tracks = [(1, 1, 42, 7, 0), (1, 2, 2**40, 31, 1), (2, 1, 42, 5, 1)]
        self.db.executemany("INSERT INTO track_link_state VALUES(?,?,?,?,?)", tracks)
        migration = (SQL.parent / "migrations/56.sqm").read_text(encoding="utf-8")
        self.db.executescript("BEGIN;\n" + migration + "\nCOMMIT;")
        self.assertEqual(self.link_rows("getTrackLinks"), tracks)
        self.assertEqual(self.link_rows("getCategoryLinks"), [(1, 3, 8, 0)])
        self.assertEqual(self.db.execute("SELECT remote_id FROM manga_sync").fetchall(), [(42,)])
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])
        migrated = self.db.execute(objects).fetchall()
        self.db.executescript("DROP TABLE category_link_state; DROP TABLE track_link_state;")
        self.db.executescript(schema("sync_links", "getCategoryLinks"))
        self.assertEqual(self.db.execute(objects).fetchall(), migrated)
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_restore_unlinks_one_category_including_legacy_duplicates_without_touching_peers(self):
        self.init_sync_links()
        self.db.executescript(schema("sync_links", "getCategoryLinks"))
        self.db.executemany("INSERT INTO mangas_categories(manga_id,category_id) VALUES(?,?)",
                            [(1, 3), (2, 3), (1, 4)])
        self.db.execute("UPDATE mangas SET is_syncing=0")
        self.db.execute(query("mangas_categories", "deleteMangaCategory"), dict(mangaId=1, categoryId=3))
        self.assertEqual(self.db.execute("SELECT manga_id,category_id FROM mangas_categories ORDER BY manga_id").fetchall(),
                         [(1, 4), (2, 3)])
        self.assertEqual(self.db.execute("SELECT version FROM mangas WHERE _id=1").fetchone(), (7,))
        self.assertEqual(self.link_rows("getCategoryLinks"), [])

    def test_link_revisions_are_independent_and_track_removals_keep_remote_identity(self):
        self.init_sync_links()
        self.db.executescript(schema("sync_links", "getCategoryLinks"))
        category = dict(mangaId=1, categoryId=3)
        tracker = dict(mangaId=1, syncId=1)
        self.db.execute(query("sync_links", "advanceCategoryLink"), dict(category, removed=True))
        self.db.execute(query("sync_links", "advanceCategoryLink"), dict(category, categoryId=4, removed=False))
        self.db.execute(query("sync_links", "advanceTrackLink"), dict(tracker, remoteId=42, removed=True))
        self.assertEqual(self.link_rows("getCategoryLinks"), [(1, 3, 1, 1), (1, 4, 1, 0)])
        self.assertEqual(self.link_rows("getTrackLinks"), [(1, 1, 42, 1, 1)])
        for _ in range(2):
            self.db.execute(query("sync_links", "putCategoryLink"), dict(category, revision=5, removed=True))
            self.db.execute(query("sync_links", "putTrackLink"), dict(tracker, remoteId=42, revision=12, removed=True))
        self.db.execute(query("sync_links", "advanceTrackLink"), dict(tracker, remoteId=2**40, removed=False))
        self.db.execute(query("sync_links", "advanceCategoryLink"), dict(category, removed=False))
        self.assertEqual(self.link_rows("getTrackLinks"), [(1, 1, 42, 12, 1), (1, 1, 2**40, 1, 0)])
        self.assertEqual(self.link_rows("getBackupCategoryLinks"), [(1, 25, 6, 0), (1, 11, 1, 0)])
        self.db.execute(query("sync_links", "clearCategoryLink"), category)
        self.assertEqual(self.link_rows("getCategoryLinks"), [(1, 4, 1, 0)])

    def test_rebinding_preserves_other_removals_and_allows_one_active_track_per_service(self):
        self.init_sync_links()
        self.db.executescript(schema("sync_links", "getCategoryLinks"))
        put = query("sync_links", "putTrackLink")
        advance = query("sync_links", "advanceTrackLink")
        tracker = dict(mangaId=1, syncId=1)
        for _ in range(2):
            self.db.execute(put, dict(tracker, remoteId=42, revision=7, removed=False))
        self.db.execute(put, dict(tracker, remoteId=99, revision=11, removed=True))
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute(advance, dict(tracker, remoteId=88, removed=False))
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute(put, dict(tracker, remoteId=99, revision=12, removed=False))
        self.db.execute(advance, dict(tracker, remoteId=42, removed=True))
        self.db.execute(advance, dict(tracker, remoteId=88, removed=False))
        self.assertEqual(self.link_rows("getTrackLinks"), [(1, 1, 42, 8, 1), (1, 1, 88, 1, 0), (1, 1, 99, 11, 1)])
        self.db.execute(advance, dict(tracker, remoteId=88, removed=True))
        self.db.execute(advance, dict(tracker, remoteId=42, removed=False))
        self.assertEqual(self.link_rows("getTrackLinks"), [(1, 1, 42, 9, 0), (1, 1, 88, 2, 1), (1, 1, 99, 11, 1)])

    def test_exhausted_rebind_rolls_back_the_previous_removal(self):
        self.init_sync_links()
        self.db.executescript(schema("sync_links", "getCategoryLinks"))
        current = dict(mangaId=1, syncId=1, remoteId=42)
        target = dict(mangaId=1, syncId=1, remoteId=99)
        with self.db:
            self.db.execute(query("sync_links", "putTrackLink"), dict(current, revision=5, removed=False))
            self.db.execute(query("sync_links", "putTrackLink"), dict(target, revision=2**63 - 2, removed=True))
        before = self.link_rows("getTrackLinks")
        with self.assertRaises(sqlite3.IntegrityError), self.db:
            self.db.execute(query("sync_links", "advanceTrackLink"), dict(current, removed=True))
            self.db.execute(query("sync_links", "advanceTrackLink"), dict(target, removed=False))
        self.assertEqual(self.link_rows("getTrackLinks"), before)
        self.assertEqual(self.db.execute("SELECT remote_id FROM manga_sync").fetchall(), [(42,)])

    def test_link_guards_cover_read_and_removed_titles_and_cascade_on_cleanup(self):
        self.init_sync_links()
        self.db.executescript(schema("sync_links", "getCategoryLinks"))
        self.db.executemany(query("sync_links", "putCategoryLink"), [
            dict(mangaId=2, categoryId=3, revision=4, removed=True),
            dict(mangaId=1, categoryId=4, revision=9, removed=True),
            dict(mangaId=1, categoryId=3, revision=4, removed=False),
        ])
        self.db.executemany(query("sync_links", "putTrackLink"), [
            dict(mangaId=2, syncId=1, remoteId=42, revision=8, removed=True),
            dict(mangaId=2, syncId=1, remoteId=11, revision=3, removed=True),
            dict(mangaId=1, syncId=2, remoteId=64, revision=2, removed=True),
            dict(mangaId=1, syncId=1, remoteId=42, revision=7, removed=False),
        ])
        self.db.execute("UPDATE mangas SET favorite=0")
        self.db.execute("UPDATE mangas SET favorite_modified_at=NULL WHERE _id=1")
        self.db.execute("UPDATE mangas SET favorite_modified_at=500 WHERE _id=2")
        self.db.execute("UPDATE chapters SET last_page_read=7 WHERE manga_id=1")
        for kind in ("Category", "Track"):
            selected = query("sync_links", f"getSelected{kind}Links")
            all_rows = self.link_rows(f"get{kind}Links")
            self.assertEqual(self.db.execute(selected, {"includeRead": 1}).fetchall(), all_rows)
            self.assertEqual(self.db.execute(selected, {"includeRead": 0}).fetchall(), [row for row in all_rows if row[0] == 2])
        self.assertEqual(self.link_rows("getBackupCategoryLinks"), [(1, 25, 4, 0), (1, 11, 9, 1), (2, 25, 4, 1)])
        self.db.execute("DELETE FROM categories WHERE _id=4")
        self.db.execute("DELETE FROM mangas WHERE _id=2")
        self.assertEqual(self.link_rows("getCategoryLinks"), [(1, 3, 4, 0)])
        self.assertEqual(self.link_rows("getTrackLinks"), [(1, 1, 42, 7, 0), (1, 2, 64, 2, 1)])
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_invalid_or_exhausted_link_revisions_abort_atomically(self):
        self.init_sync_links()
        self.db.executescript(schema("sync_links", "getCategoryLinks"))
        for kind, key, field in (
            ("Category", dict(mangaId=1, categoryId=3), "categoryId"),
            ("Track", dict(mangaId=1, syncId=1, remoteId=42), "remoteId"),
        ):
            put = query("sync_links", f"put{kind}Link")
            for invalid in ({field: 0}, {"removed": 2}, {"revision": 0}, {"revision": 2**63 - 1}):
                with self.assertRaises(sqlite3.IntegrityError):
                    self.db.execute(put, dict(key, revision=1, removed=False) | invalid)
            with self.db:
                self.db.execute(put, dict(key, revision=2**63 - 2, removed=False))
            with self.assertRaises(sqlite3.IntegrityError), self.db:
                self.db.execute("DELETE FROM manga_sync WHERE manga_id=1")
                self.db.execute("DELETE FROM mangas_categories WHERE manga_id=1")
                self.db.execute(query("sync_links", f"advance{kind}Link"), dict(key, removed=True))
            self.assertEqual(self.link_rows(f"get{kind}Links"), [(*key.values(), 2**63 - 2, 0)])
            self.assertEqual(self.db.execute("SELECT category_id FROM mangas_categories").fetchall(), [(3,)])
            self.assertEqual(self.db.execute("SELECT remote_id FROM manga_sync").fetchall(), [(42,)])
    # KMK <--

    def test_sync_tracker_state_observes_progress_binding_and_removal(self):
        self.db.executescript(schema("manga_sync", "delete"))
        self.clear_flags(1)
        sql = query("mangas", "getSyncTrackerState").replace(":includeRead", "0")
        self.assertEqual(self.db.execute(sql).fetchall(), [])
        self.db.execute("""INSERT INTO manga_sync(manga_id,sync_id,remote_id,library_id,title,
                        last_chapter_read,total_chapters,status,score,remote_url,start_date,finish_date)
                        VALUES(1,1,42,10,'fixture',3,0,0,0,'fixture',0,0)""")
        before = self.db.execute(sql).fetchall()
        self.assertEqual(len(before), 1)
        self.db.execute("UPDATE manga_sync SET last_chapter_read=4 WHERE manga_id=1")
        self.assertNotEqual(self.db.execute(sql).fetchall(), before)
        before = self.db.execute(sql).fetchall()
        self.db.execute("UPDATE manga_sync SET remote_id=43 WHERE manga_id=1")
        self.assertNotEqual(self.db.execute(sql).fetchall(), before)
        self.db.execute("DELETE FROM manga_sync WHERE manga_id=1")
        self.assertEqual(self.db.execute(sql).fetchall(), [])
        self.assertEqual(self.db.execute("SELECT version FROM mangas WHERE _id=1").fetchone(), (7,))

    def test_sync_manga_state_ignores_scheduler_but_detects_unversioned_edits(self):
        self.clear_flags(1)
        sql = query("mangas", "getSyncMangaState").replace(":includeRead", "0")
        before = self.db.execute(sql).fetchall()
        self.db.execute("UPDATE mangas SET last_update=100,next_update=200,cover_last_modified=300 WHERE _id=1")
        self.assertEqual(self.db.execute(sql).fetchall(), before)
        self.db.execute("UPDATE mangas SET notes='changed' WHERE _id=1")
        self.assertNotEqual(self.db.execute(sql).fetchall(), before)
        self.assertEqual(self.db.execute("SELECT version FROM mangas WHERE _id=1").fetchone(), (7,))
        before = self.db.execute(sql).fetchall()
        self.db.execute("UPDATE chapters SET last_page_read=4 WHERE _id=1")
        self.assertNotEqual(self.db.execute(sql).fetchall(), before)

    def test_sync_chapter_structure_detects_additions_and_removals(self):
        sql = query("mangas", "getSyncChapterStructure").replace(":includeRead", "0")
        self.assertEqual(self.db.execute(sql).fetchall(), [(1, 1, 1), (2, 1, 2)])
        self.db.execute("""INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                        chapter_number,source_order,date_fetch,date_upload)
                        VALUES(3,1,'/new','fixture',0,0,0,2,2,0,0)""")
        self.assertEqual(self.db.execute(sql).fetchall(), [(1, 2, 3), (2, 1, 2)])
        self.db.execute("DELETE FROM chapters WHERE _id=1")
        self.assertEqual(self.db.execute(sql).fetchall(), [(1, 1, 3), (2, 1, 2)])
        self.db.execute("DELETE FROM chapters WHERE _id=3")
        self.assertEqual(self.db.execute(sql).fetchall(), [(1, 0, None), (2, 1, 2)])

    def test_sync_category_links_detect_removal_without_version_change(self):
        self.db.executescript(schema("categories", "getCategory"))
        self.db.executescript(schema("mangas_categories", "insert"))
        self.db.execute("INSERT INTO categories(_id,name,sort,flags,manga_order) VALUES(1,'fixture',0,0,'')")
        self.db.execute("INSERT INTO mangas_categories(manga_id,category_id) VALUES(1,1)")
        self.clear_flags(1)
        sql = query("mangas", "getSyncCategoryLinks").replace(":includeRead", "0")
        self.assertEqual(self.db.execute(sql).fetchall(), [(1, 1)])
        self.db.execute("DELETE FROM mangas_categories WHERE manga_id=1")
        self.assertEqual(self.db.execute(sql).fetchall(), [])
        self.assertEqual(self.db.execute("SELECT version FROM mangas WHERE _id=1").fetchone(), (7,))

    def test_batched_dependent_guards_match_single_title_queries(self):
        self.init_history()
        self.db.executescript(schema("manga_sync", "delete"))
        self.db.executescript(schema("categories", "getCategory"))
        self.db.executescript(schema("mangas_categories", "insert"))
        # A remote favorite may match a local non-favorite with no prior sync timestamp.
        self.db.execute("UPDATE mangas SET favorite=0 WHERE _id=2")
        self.db.execute("UPDATE mangas SET favorite_modified_at=NULL WHERE _id=2")
        self.db.executemany("INSERT INTO history(chapter_id,last_read,time_read) VALUES(?,?,?)",
                            [(1, 100, 10), (2, None, 20)])
        self.db.execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(1,'fixture',100,10)")
        self.db.execute("""INSERT INTO manga_sync(manga_id,sync_id,remote_id,library_id,title,
                        last_chapter_read,total_chapters,status,score,remote_url,start_date,finish_date)
                        VALUES(2,1,42,10,'fixture',3,0,0,0,'fixture',0,0)""")
        self.db.execute("INSERT INTO categories(_id,name,sort,flags,manga_order) VALUES(1,'fixture',0,0,'')")
        self.db.executemany("INSERT INTO mangas_categories(manga_id,category_id) VALUES(?,?)",
                            [(1, 0), (2, 1), (2, 1)])
        cases = [
            ("history", "getSyncHistoryByMangaIds", "getBackupHistoryByMangaId", 0, True),
            ("history", "getSyncSessionsByMangaIds", "getReadingSessions", 0, True),
            ("manga_sync", "getTracksByMangaIds", "getTracksByMangaId", 1, False),
            ("categories", "getSyncCategoryIdsByMangaIds", "getCategoriesByMangaId", 0, True),
        ]
        for table, batch, single, group_col, remove_group in cases:
            with self.subTest(batch=batch):
                sql = query(table, batch)
                rows = self.db.execute(sql.replace(":mangaIds", "(?,?)"), (1, 2)).fetchall()
                for manga_id in (1, 2, 999):
                    actual = [row[1:] if remove_group else row for row in rows if row[group_col] == manga_id]
                    single_sql = query(table, single)
                    if single == "getReadingSessions":
                        expected = self.db.execute(single_sql.replace(":mangaIds", "(?)"), (manga_id,)).fetchall()
                    else:
                        expected = self.db.execute(single_sql, {"mangaId": manga_id}).fetchall()
                    if table == "categories":
                        expected = [(row[0],) for row in expected]
                    self.assertCountEqual(actual, expected)
        before = self.db.execute(query("history", "getSyncHistoryByMangaIds").replace(":mangaIds", "(?,?)"), (1, 2)).fetchall()
        self.db.execute("UPDATE history SET time_read=99 WHERE chapter_id=2")
        after = self.db.execute(query("history", "getSyncHistoryByMangaIds").replace(":mangaIds", "(?,?)"), (1, 2)).fetchall()
        self.assertNotEqual(before, after)

    # KMK --> DB-09. Reinstall only the objects replaced by 50.sqm on the fixture tables.
    @staticmethod
    def install_pre_50_objects(db):
        db.execute("DROP INDEX idx_mangas_url_source")
        db.execute("DROP INDEX idx_chapters_manga_url")
        for migration, kind, names in (
            (13, "INDEX", ("mangas_url_index", "chapters_manga_id_index")),
            (28, "TRIGGER", ("update_last_modified_at_mangas", "update_last_modified_at_chapters")),
            (31, "TRIGGER", ("update_manga_version",)),
        ):
            sql = (SQL.parent / f"migrations/{migration}.sqm").read_text(encoding="utf-8")
            for name in names:
                if kind == "TRIGGER":
                    db.execute(f"DROP TRIGGER {name}")
                end = r"\nEND;" if kind == "TRIGGER" else ";"
                db.execute(re.search(rf"CREATE {kind} {name}\b.*?{end}", sql, re.DOTALL).group())

    def version_db(self, layout, recursive):
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        self.db.backup(db)
        db.execute("PRAGMA foreign_keys = ON")
        db.execute(f"PRAGMA recursive_triggers = {int(recursive)}")
        self.assertEqual(db.execute("PRAGMA recursive_triggers").fetchone(), (int(recursive),))
        if layout != "fresh":
            self.install_pre_50_objects(db)
            if layout == "migrated":
                db.executescript((SQL.parent / "migrations/50.sqm").read_text(encoding="utf-8"))
        return db

    def test_legacy_version_trigger_limits(self):
        db = self.version_db("legacy", True)
        for table, change in (("mangas", "description='x'"), ("chapters", "read=1")):
            before = db.execute(f"SELECT * FROM {table}").fetchall()
            with self.assertRaisesRegex(sqlite3.OperationalError, "too many levels of trigger recursion|triggers nested too deep"):
                db.execute(f"UPDATE {table} SET {change}, is_syncing=0 WHERE _id=1")
            self.assertEqual(db.execute(f"SELECT * FROM {table}").fetchall(), before)

    def test_migration_54_preserves_legacy_rows_and_matches_fresh_bookmark_clocks(self):
        migration = (SQL.parent / "migrations/54.sqm").read_text(encoding="utf-8")
        legacy = (SQL.parent / "migrations/31.sqm").read_text(encoding="utf-8")
        trigger = "update_chapter_and_manga_version"
        trigger_sql = "SELECT sql FROM sqlite_master WHERE type='trigger' AND name=?"
        expected_trigger = self.db.execute(trigger_sql, (trigger,)).fetchone()
        update = query("chapters", "update")
        defaults = dict.fromkeys(re.findall(r":(\w+)", update))
        state = """SELECT c.bookmark,c.bookmark_version,c.last_page_read,c.version,m.version
                   FROM chapters c JOIN mangas m ON m._id=c.manga_id WHERE c._id=1"""
        for migrated in (False, True):
            for recursive in (False, True):
                with self.subTest(migrated=migrated, recursive=recursive):
                    db = self.version_db("fresh", recursive)
                    if migrated:
                        db.execute(f"DROP TRIGGER {trigger}")
                        db.execute("ALTER TABLE chapters DROP COLUMN bookmark_version")
                        db.execute(re.search(rf"CREATE TRIGGER {trigger}\b.*?\nEND;", legacy, re.DOTALL).group())
                    db.execute("UPDATE chapters SET bookmark=1 WHERE _id=2")
                    if migrated:
                        rows = "SELECT * FROM chapters ORDER BY _id"
                        before = db.execute(rows).fetchall()
                        changes = db.total_changes
                        db.executescript("BEGIN;\n" + migration + "\nCOMMIT;")
                        self.assertEqual(db.total_changes, changes)
                        self.assertEqual(db.execute(rows).fetchall(), [row + (0,) for row in before])
                        self.assertEqual(db.execute(trigger_sql, (trigger,)).fetchone(), expected_trigger)
                        self.assertEqual(db.execute("PRAGMA table_info(chapters)").fetchall(),
                                         self.db.execute("PRAGMA table_info(chapters)").fetchall())
                    for table in ("mangas", "chapters"):
                        db.execute(query(table, "resetIsSyncingForManga"), {"mangaId": 1})
                    for delta, expected in (
                        (dict(bookmark=1), (1, 1, 0, 7, 8)),
                        (dict(bookmark=1), (1, 1, 0, 7, 8)),
                        (dict(lastPageRead=1), (1, 1, 1, 8, 9)),
                        (dict(lastPageRead=2), (1, 1, 2, 9, 10)),
                        (dict(bookmark=0, read=1), (0, 2, 2, 10, 11)),
                        (dict(read=0, lastPageRead=0), (0, 2, 0, 11, 12)),
                    ):
                        db.execute(update, dict(defaults, chapterId=1, isSyncing=0, **delta))
                        self.assertEqual(db.execute(state).fetchone(), expected)
                    self.assertEqual(db.execute("PRAGMA foreign_key_check").fetchall(), [])
                    self.assertEqual(db.execute("PRAGMA integrity_check").fetchone(), ("ok",))

    def test_restored_bookmark_clock_round_trips_without_local_increments(self):
        insert = query("chapters", "insert")
        sync = query("chapters", "updateSyncChapterState")
        partial = query("chapters", "update")
        payload = dict(mangaId=1, url="/restored", name="new", scanlator=None, read=0, bookmark=1,
                       lastPageRead=0, chapterNumber=2, sourceOrder=1, dateFetch=0, dateUpload=0,
                       version=10, memo=b'{}', bookmarkVersion=0)
        for revision in (0, 5):
            row_id = self.db.execute(insert, dict(payload, bookmarkVersion=revision)).lastrowid
            state = "SELECT bookmark, bookmark_version, version FROM chapters WHERE _id=?"
            self.assertEqual(self.db.execute(state, (row_id,)).fetchone(), (1, revision, 10))
            for sql, flag, clock in ((sync, 0, 8), (partial, 1, 9)):
                for _ in range(2):
                    self.db.execute(sql, dict(payload, chapterId=row_id, isSyncing=1, bookmark=flag, bookmarkVersion=clock))
                    self.clear_flags(1)
                    self.assertEqual(self.db.execute(state, (row_id,)).fetchone(), (flag, clock, 10))
            self.db.execute("UPDATE chapters SET bookmark=0 WHERE _id=?", (row_id,))
            self.assertEqual(self.db.execute(state, (row_id,)).fetchone(), (0, 10, 10))

    def test_bookmark_revision_overflow_aborts_the_entire_change(self):
        self.clear_flags(1)
        self.db.execute("UPDATE chapters SET bookmark_version=? WHERE _id=1", (2**63 - 2,))
        self.db.execute("UPDATE chapters SET last_page_read=3 WHERE _id=1")
        state = """SELECT c.bookmark,c.bookmark_version,c.last_page_read,c.version,m.version
                   FROM chapters c JOIN mangas m ON m._id=c.manga_id WHERE c._id=1"""
        before = self.db.execute(state).fetchone()
        with self.assertRaisesRegex(sqlite3.IntegrityError, "Bookmark version overflow"):
            self.db.execute("UPDATE chapters SET bookmark=1, last_page_read=4 WHERE _id=1")
        self.assertEqual(self.db.execute(state).fetchone(), before)

    WRITABLE_LAYOUTS = (("legacy", False), ("migrated", False), ("migrated", True),
                        ("fresh", False), ("fresh", True))

    def test_null_description_updates_increment_version_once(self):
        for layout, recursive in self.WRITABLE_LAYOUTS:
            with self.subTest(layout=layout, recursive=recursive):
                db = self.version_db(layout, recursive)
                expected = (7, 7, 8, 8, 8) if layout == "legacy" else (8, 8, 9, 10, 10)
                for value, version in zip(("x", "x", "y", None, None), expected):
                    db.execute("UPDATE mangas SET description=?, is_syncing=0 WHERE _id=1", (value,))
                    self.assertEqual(db.execute("SELECT version FROM mangas WHERE _id=1").fetchone(), (version,))
                db.execute("UPDATE mangas SET description='sync', is_syncing=1 WHERE _id=1")
                self.assertEqual(db.execute("SELECT version FROM mangas WHERE _id=1").fetchone(), (expected[-1],))

    def test_partial_update_treats_null_description_as_omitted(self):
        # The shared partial SQL update cannot express an explicit description removal.
        update = query("mangas", "update")
        args = dict.fromkeys(re.findall(r":(\w+)", update))
        args.update(mangaId=1, version=10, isSyncing=1)
        for layout, recursive in self.WRITABLE_LAYOUTS:
            with self.subTest(layout=layout, recursive=recursive):
                db = self.version_db(layout, recursive)
                db.execute("UPDATE mangas SET description='keep', version=9 WHERE _id=1")
                for _ in range(2):
                    db.execute(update, args)
                    db.execute(query("mangas", "resetIsSyncingForManga"), {"mangaId": 1})
                    row = db.execute("SELECT description,version,is_syncing FROM mangas WHERE _id=1").fetchone()
                    self.assertEqual(row, ("keep", 10, 0))

    def test_recursive_triggers_terminate_without_extra_version_changes(self):
        for layout in ("fresh", "migrated"):
            for recursive in (False, True):
                with self.subTest(layout=layout, recursive=recursive):
                    db = self.version_db(layout, recursive)
                    db.execute("UPDATE mangas SET favorite=0, description='x', is_syncing=0 WHERE _id=1")
                    self.assertGreater(db.execute("SELECT favorite_modified_at FROM mangas WHERE _id=1").fetchone()[0], 0)
                    versions = "SELECT m.version,c.version FROM mangas m JOIN chapters c ON c.manga_id=m._id WHERE m._id=1"
                    self.assertEqual(db.execute(versions).fetchone(), (8, 7))
                    db.execute("UPDATE chapters SET last_page_read=8, bookmark=1, read=1, is_syncing=0 WHERE _id=1")
                    self.assertEqual(db.execute(versions).fetchone(), (9, 8))
                    db.execute("UPDATE mangas SET is_syncing=1 WHERE _id=1")
                    db.execute("UPDATE chapters SET last_page_read=9 WHERE _id=1")
                    self.assertEqual(db.execute(versions).fetchone(), (9, 9))

    def test_mixed_trigger_layouts_apply_and_replay_selected_sync_rows(self):
        # Exercise SQL writes after winner selection, without emulating a Kotlin client or transport.
        projection = """SELECT m.description,m.version,c.last_page_read,c.version,m.is_syncing,c.is_syncing
                        FROM mangas m JOIN chapters c ON c.manga_id=m._id WHERE m._id=1"""
        update = query("mangas", "update")
        def transfer(source, target, expected):
            source.commit()
            row = source.execute(projection).fetchone()
            self.assertEqual(row, expected)
            description, version, page, chapter_version, _, _ = row
            args = dict.fromkeys(re.findall(r":(\w+)", update))
            args.update(mangaId=1, description=description, version=version, isSyncing=1)
            for _ in range(2):
                with target:
                    target.execute(update, args)
                    target.execute(query("chapters", "updateSyncChapterState"), dict(
                        chapterId=1, name="fixture", scanlator=None, chapterNumber=1, read=0, bookmark=0,
                        lastPageRead=page, sourceOrder=1, dateUpload=0, version=chapter_version, memo=b"{}", bookmarkVersion=0))
                    for table in ("mangas", "chapters"):
                        target.execute(query(table, "resetIsSyncingForManga"), {"mangaId": 1})
                self.assertEqual(target.execute(projection).fetchone(), expected)
            self.assertEqual(target.execute("PRAGMA foreign_key_check").fetchall(), [])
            self.assertEqual(target.execute("PRAGMA integrity_check").fetchone(), ("ok",))

        for left in self.WRITABLE_LAYOUTS:
            for right in self.WRITABLE_LAYOUTS:
                with self.subTest(left=left, right=right):
                    a, b = self.version_db(*left), self.version_db(*right)
                    a.execute("UPDATE mangas SET description='first', is_syncing=0 WHERE _id=1")
                    a.execute("UPDATE chapters SET last_page_read=8, is_syncing=0 WHERE _id=1")
                    version = 8 if left[0] == "legacy" else 9
                    transfer(a, b, ("first", version, 8, 8, 0, 0))
                    b.execute("UPDATE mangas SET description='next' WHERE _id=1")
                    b.execute("UPDATE chapters SET last_page_read=9 WHERE _id=1")
                    transfer(b, a, ("next", version + 2, 9, 9, 0, 0))
                    a.execute("UPDATE chapters SET last_page_read=10 WHERE _id=1")
                    transfer(a, b, ("next", version + 3, 10, 10, 0, 0))
    # KMK <--

    def test_migration_50_preserves_legacy_data_and_matches_fresh_schema(self):
        self.init_history()
        self.db.execute("INSERT INTO history(chapter_id,last_read,time_read) VALUES(1,100,20)")
        self.db.execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(1,'a',100,20)")
        self.db.execute("UPDATE mangas SET url='/fixture/1' WHERE _id=2")
        objects = ("mangas", "chapters", "history", "reading_sessions")
        def snapshot():
            return [self.db.execute(f"SELECT * FROM {table} ORDER BY _id").fetchall()
                    for table in objects]

        def schema_objects():
            return self.db.execute(
                """SELECT type,name,tbl_name,sql FROM sqlite_master
                   WHERE sql IS NOT NULL AND type IN ('index','trigger') ORDER BY name"""
            ).fetchall()

        expected_schema = schema_objects()
        self.install_pre_50_objects(self.db)
        before = snapshot()
        migration = ROOT / "data/src/main/sqldelight/tachiyomi/migrations/50.sqm"
        self.db.executescript("BEGIN;\n" + migration.read_text(encoding="utf-8") + "\nCOMMIT;")
        self.assertEqual(snapshot(), before)
        self.assertEqual(schema_objects(), expected_schema)
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])
        self.assertEqual(self.db.execute("PRAGMA integrity_check").fetchone(), ("ok",))
        self.assertEqual(self.db.execute(query("mangas", "countMangaByUrlAndSource"),
                                         {"url": "/fixture/1", "source": 1}).fetchone(), (2,))
        self.clear_flags(1)
        self.db.execute("UPDATE mangas SET description='new' WHERE _id=1")
        self.assertEqual(self.db.execute("SELECT version FROM mangas WHERE _id=1").fetchone(), (8,))

    def test_relink_missing_merged_child_preserves_settings_and_existing_binding(self):
        self.db.executescript(schema("merged", "selectByMergeId"))
        self.db.executemany("""INSERT INTO merged(_id,info_manga,get_chapter_updates,
                            chapter_sort_mode,chapter_priority,download_chapters,
                            merge_id,merge_url,manga_id,manga_url,manga_source)
                            VALUES(?,1,0,2,7,0,2,'/merge',?,'/fixture/1',?)""",
                            [(1, None, 1), (2, 2, 2)])
        sql = query("merged", "relinkMissingChild")
        self.db.execute(sql, {"mangaId": 1, "referenceId": 1})
        self.db.execute(sql, {"mangaId": 1, "referenceId": 2})
        self.assertEqual(self.db.execute("""SELECT manga_id, manga_source, chapter_sort_mode,
                                           chapter_priority, download_chapters
                                           FROM merged ORDER BY _id""").fetchall(),
                         [(1, 1, 2, 7, 0), (2, 2, 2, 7, 0)])
        self.db.execute("DELETE FROM mangas WHERE _id=1")
        self.assertEqual(self.db.execute("SELECT manga_id FROM merged WHERE _id=1").fetchone(),
                         (None,))
        self.assertEqual(self.db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_migration_final_removal_rolls_back_if_postcondition_fails(self):
        # Destination was committed in an earlier stage. Use the same update
        # query as the Android repository for the final original removal.
        self.db.execute("UPDATE mangas SET date_added = 100 WHERE _id IN (1, 2)")
        self.db.execute("UPDATE chapters SET read = 1 WHERE _id IN (1, 2)")
        self.db.commit()
        sql = query("mangas", "update")
        args = dict.fromkeys(re.findall(r":(\w+)", sql))
        args.update(mangaId=1, favorite=0, dateAdded=0)
        with self.assertRaises(RuntimeError):
            with self.db:
                self.db.execute(sql, args)
                self.assertEqual(self.db.execute(
                    "SELECT favorite, date_added FROM mangas WHERE _id = 1"
                ).fetchone(), (0, 0))
                raise RuntimeError("injected verification failure")
        self.assertEqual(self.db.execute(
            "SELECT favorite, date_added FROM mangas ORDER BY _id"
        ).fetchall(), [(1, 100), (1, 100)])
        self.assertEqual(self.db.execute(
            "SELECT read FROM chapters ORDER BY _id"
        ).fetchall(), [(1,), (1,)])

    def test_migration_original_removal_rejected_by_sqlite_retains_both_entries(self):
        self.db.execute("UPDATE mangas SET date_added = 100 WHERE _id IN (1, 2)")
        self.db.executescript("""
            CREATE TRIGGER reject_migration_removal BEFORE UPDATE OF favorite ON mangas
            WHEN OLD._id = 1 AND NEW.favorite = 0
            BEGIN SELECT RAISE(ABORT, 'injected write failure'); END;
        """)
        sql = query("mangas", "update")
        args = dict.fromkeys(re.findall(r":(\w+)", sql))
        args.update(mangaId=1, favorite=0, dateAdded=0)
        with self.assertRaises(sqlite3.IntegrityError):
            with self.db:
                self.db.execute(sql, args)
        self.assertEqual(self.db.execute(
            "SELECT favorite, date_added FROM mangas ORDER BY _id"
        ).fetchall(), [(1, 100), (1, 100)])

    def test_rollback_restores_previous_flags_and_progress(self):
        self.db.execute("BEGIN")
        self.clear_flags(1)
        self.db.execute("UPDATE chapters SET last_page_read = 3 WHERE _id = 1")
        self.db.rollback()
        self.assertEqual(self.db.execute(
            "SELECT is_syncing, version, last_page_read FROM chapters WHERE _id = 1"
        ).fetchone(), (1, 7, 0))


if __name__ == "__main__":
    # KMK --> Include the SQL checks in both existing CI entry points.
    from test_audit_child_sources import ChildSourcesTest
    from test_audit_sync_order import SyncOrderTest
    # KMK <--
    unittest.main()
