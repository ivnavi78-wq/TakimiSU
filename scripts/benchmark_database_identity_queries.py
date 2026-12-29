"""Compare legacy and migrated non-unique identity indexes on synthetic data; never open a user DB."""
import sqlite3
from test_database_restore_sql import ROOT, schema, query


# KMK -->
TITLES = 1805
CHAPTERS = 450_000


def cumulative(owner):
    """Number of chapters through this one-based owner, using integer arithmetic."""
    return owner + (CHAPTERS - TITLES) * owner * owner // (TITLES * TITLES)


def chapter_rows():
    for owner in range(1, TITLES + 1):
        first = cumulative(owner - 1)
        length = cumulative(owner) - first
        for number in range(1, length + 1):
            key = first + number
            yield (key, owner, f"/chapter/{number}", f"Chapter {number}", f"team-{owner % 7}",
                   key % 2, int(key % 11 == 0), key % 37, number, length - number,
                   1700000000 + key, 1600000000 + key, key % 5, b'{"note":"fixture"}')


def populate(db):
    db.executemany(
        """INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,
            viewer,chapter_flags,cover_last_modified,date_added)
            VALUES (?,?,?,?,0,1,1,0,0,0,0)""",
        ((i, i % 20, f"/manga/{i // 20}", f"Title {i}") for i in range(1, TITLES + 1)),
    )
    db.executemany(
        """INSERT INTO chapters(_id,manga_id,url,name,scanlator,read,bookmark,last_page_read,
            chapter_number,source_order,date_fetch,date_upload,version,memo)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)""", chapter_rows(),
    )
    db.commit()


def create_tables(db):
    db.executescript(schema("mangas", "getMangaById"))
    db.executescript(schema("chapters", "getChapterById"))


def prepare_source(db):
    create_tables(db)
    # Recreate the old identity index layout before populating the fixture.
    db.executescript("""
        DROP INDEX idx_mangas_url_source;
        CREATE INDEX mangas_url_index ON mangas(url);
        DROP INDEX idx_chapters_manga_url;
        CREATE INDEX chapters_manga_id_index ON chapters(manga_id);
    """)
    populate(db)


def migrate(db):
    migration = ROOT / "data/src/main/sqldelight/tachiyomi/migrations/50.sqm"
    db.executescript(migration.read_text(encoding="utf-8"))


def check_distribution(db):
    assert db.execute("SELECT count(*) FROM mangas").fetchone()[0] == TITLES
    assert db.execute("SELECT count(*) FROM chapters").fetchone()[0] == CHAPTERS
    actual = db.execute("SELECT manga_id,count(*),min(_id),max(_id) FROM chapters GROUP BY manga_id ORDER BY manga_id")
    expected = [(i, cumulative(i) - cumulative(i - 1), cumulative(i - 1) + 1, cumulative(i))
                for i in range(1, TITLES + 1)]
    assert actual.fetchall() == expected
# KMK <--


def measure(db, sql, args):
    steps = 0

    def tick():
        nonlocal steps
        steps += 1
        return 0

    db.set_progress_handler(tick, 1)
    try:
        rows = db.execute(sql, args).fetchall()
    finally:
        db.set_progress_handler(None, 0)
    plan = db.execute("EXPLAIN QUERY PLAN " + sql, args).fetchall()
    return rows, steps, [row[3] for row in plan]


def main():
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    with sqlite3.connect(":memory:") as db:
        db.execute("PRAGMA foreign_keys = ON")
        prepare_source(db)
        check_distribution(db)
        db.execute("ANALYZE")
        cases = [
            ("manga", query("mangas", "countMangaByUrlAndSource"),
             {"url": "/manga/50", "source": 0}),
            ("chapter", query("chapters", "getChapterByUrlAndMangaId"),
             {"chapterUrl": "/chapter/51", "mangaId": 1000}),
        ]
        baseline = [measure(db, sql, args) for _, sql, args in cases]
        before_pages = db.execute("PRAGMA page_count").fetchone()[0] - db.execute("PRAGMA freelist_count").fetchone()[0]
        migrate(db)
        db.execute("ANALYZE")
        after_pages = db.execute("PRAGMA page_count").fetchone()[0] - db.execute("PRAGMA freelist_count").fetchone()[0]
        print(f"Used database pages: {before_pages} -> {after_pages}; page size {db.execute('PRAGMA page_size').fetchone()[0]} bytes")
        print(f"SQLite {sqlite3.sqlite_version}; {TITLES:,} synthetic titles / {CHAPTERS:,} chapters")
        for (name, sql, args), before in zip(cases, baseline):
            after = measure(db, sql, args)
            assert before[0] == after[0] and len(after[0]) == 1, "Migration changed result"
            print(f"{name}: VM steps {before[1]} -> {after[1]}")
            print(f"  baseline: {before[2]}")
            print(f"  migrated: {after[2]}")
        benchmark_sync_comparison(db)
        benchmark_dependent_guards(db)
        benchmark_history_lookup(db)
        benchmark_update_errors(db)
        benchmark_sync_identity_map(db)  # adds a separate 20,000-title catalog cache


def benchmark_sync_comparison(db, title_count=TITLES):
    """Use actual SQLDelight query text and identical projections for both paths."""
    import time

    db.execute("CREATE TABLE IF NOT EXISTS excluded_scanlators(manga_id INTEGER, scanlator TEXT)")
    old_sql = query("chapters", "getChaptersByMangaId")
    new_sql = query("chapters", "getSyncChapterComparisonByMangaId")
    # KMK -->
    columns = ("url", "name", "scanlator", "chapter_number", "version", "read", "bookmark",
               "last_page_read", "date_upload", "bookmark_version")
    # KMK <--
    sample = range(1, title_count + 1, 20)
    old_steps = new_steps = old_cells = new_cells = 0
    for manga_id in sample:
        args = {"mangaId": manga_id, "applyFilter": 0, "bookmarkUnmask": 0, "bookmarkMask": 0}
        cursor = db.execute(old_sql, args)
        indices = [tuple(c[0] for c in cursor.description).index(name) for name in columns]
        cursor.close()
        before, steps, _ = measure(db, old_sql, args)
        after, narrower_steps, _ = measure(db, new_sql, {"mangaId": manga_id})
        assert sorted(tuple(row[i] for i in indices) for row in before) == sorted(after)
        old_steps += steps
        new_steps += narrower_steps
        old_cells += sum(len(row) for row in before)
        new_cells += sum(len(row) for row in after)
    print(f"Sync comparison: {len(sample)} sampled titles; VM steps {old_steps} -> {new_steps}; materialized SQL cells {old_cells} -> {new_cells}")
    for changed_percent, enabled in [(0, True), (50, True), (100, True), (0, False)]:
        elapsed = []
        for optimized in (False, True):
            reads = 0
            started = time.perf_counter()
            for manga_id in range(1, title_count + 1):
                changed = manga_id % 100 < changed_percent
                if optimized and (not enabled or changed):
                    continue
                args = {"mangaId": manga_id}
                if not optimized:
                    args.update(applyFilter=0, bookmarkUnmask=0, bookmarkMask=0)
                db.execute(new_sql if optimized else old_sql, args).fetchall()
                reads += 1
            elapsed.append((reads, time.perf_counter() - started))
        print(f"Sync comparison enabled={enabled}, prior differences={changed_percent}%: "
              f"queries {elapsed[0][0]} -> {elapsed[1][0]}, "
              f"SQL-only wall seconds {elapsed[0][1]:.3f} -> {elapsed[1][1]:.3f}")
    print("Synthetic SQLite only; excludes Kotlin object conversion, device I/O, guards, network and restore.")


def benchmark_dependent_guards(db, title_count=TITLES):
    """Compare pre-restore dependent-row snapshots; individual restore rechecks remain."""
    import time

    db.executescript(schema("history", "getHistoryByMangaId"))
    db.executescript((ROOT / "data/src/main/sqldelight/tachiyomi/migrations/49.sqm").read_text(encoding="utf-8"))
    db.executescript(schema("manga_sync", "delete"))
    db.executescript(schema("categories", "getCategory"))
    db.executescript(schema("mangas_categories", "insert"))
    db.executemany("INSERT INTO history(chapter_id,last_read,time_read) VALUES(?,100,10)",
                   ((cumulative(i - 1) + 1,) for i in range(1, title_count + 1)))
    db.executemany("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES(?,?,100,10)",
                   ((cumulative(i - 1) + 1, f"session-{i}") for i in range(1, title_count + 1)))
    db.executemany("""INSERT INTO manga_sync(manga_id,sync_id,remote_id,library_id,title,
                   last_chapter_read,total_chapters,status,score,remote_url,start_date,finish_date)
                   VALUES(?,1,42,10,'fixture',3,0,0,0,'fixture',0,0)""",
                   ((i,) for i in range(1, title_count + 1)))
    db.executemany("INSERT INTO mangas_categories(manga_id,category_id) VALUES(?,0)",
                   ((i,) for i in range(1, title_count + 1)))
    db.commit()
    db.execute("ANALYZE")
    cases = [
        ("history", "getSyncHistoryByMangaIds", "getBackupHistoryByMangaId", 0, True),
        ("history", "getSyncSessionsByMangaIds", "getReadingSessions", 0, True),
        ("manga_sync", "getTracksByMangaIds", "getTracksByMangaId", 1, False),
        ("categories", "getSyncCategoryIdsByMangaIds", "getCategoriesByMangaId", 0, True),
    ]
    old_count = new_count = 0
    old_time = new_time = 0.0
    ids = list(range(1, title_count + 1))
    for table, batch, single, group_col, remove_group in cases:
        before = {}
        old_sql = query(table, single).replace(":mangaIds", "(?)").replace(":mangaId", "?")
        started = time.perf_counter()
        for manga_id in ids:
            rows = db.execute(old_sql, (manga_id,)).fetchall()
            before[manga_id] = [(row[0],) for row in rows] if table == "categories" else rows
            old_count += 1
        old_time += time.perf_counter() - started
        after = {manga_id: [] for manga_id in ids}
        started = time.perf_counter()
        for offset in range(0, len(ids), 400):
            chunk = ids[offset:offset + 400]
            sql = query(table, batch).replace(":mangaIds", "(" + ",".join("?" for _ in chunk) + ")")
            for row in db.execute(sql, chunk):
                after[row[group_col]].append(row[1:] if remove_group else row)
            new_count += 1
        new_time += time.perf_counter() - started
        assert all(sorted(before[i]) == sorted(after[i]) for i in ids), batch
    print(f"Dependent guard baseline: {title_count} titles; queries {old_count} -> {new_count}; "
          f"SQL and grouping seconds {old_time:.3f} -> {new_time:.3f}; equivalent rows")
    print("Per-title transaction rechecks unchanged; synthetic workload, not Android timings.")


def benchmark_sync_identity_map(db):
    """Materialization comparison with a much larger synthetic catalog cache."""
    db.executemany("""INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,
                   viewer,chapter_flags,cover_last_modified,date_added)
                   VALUES(?,?,?,'fixture',0,0,0,0,0,0,0)""",
                   ((i, i % 20, f"/cache/{i}") for i in range(TITLES + 1, TITLES + 20_001)))
    db.commit()
    db.execute("ANALYZE")
    incoming = [(row[0], row[1]) for row in db.execute("SELECT source,url FROM mangas WHERE favorite=1")]
    keys = set(incoming)
    all_rows, all_steps, _ = measure(db, query("mangas", "getAllManga"), ())
    columns = [col[0] for col in db.execute("SELECT * FROM mangas LIMIT 0").description]
    source_col, url_col = columns.index("source"), columns.index("url")
    expected = [row for row in all_rows if (row[source_col], row[url_col]) in keys]
    rows, steps, calls = [], 0, 0
    for source in sorted({source for source, _ in incoming}):
        urls = [url for s, url in incoming if s == source]
        for offset in range(0, len(urls), 400):
            chunk = urls[offset:offset+400]
            sql = query("mangas", "getSyncMangasBySourceAndUrls").replace(":source", "?").replace(":urls", "(" + ",".join("?" for _ in chunk) + ")")
            batch, count, _ = measure(db, sql, [source] + chunk)
            rows.extend(batch)
            steps += count
            calls += 1
    assert sorted(expected) == sorted(rows)
    print(f"Sync identity map: materialized rows {len(all_rows)} -> {len(rows)}; "
          f"VM steps {all_steps} -> {steps}; SQL queries 1 -> {calls}; equivalent incoming matches")


# KMK -->
def benchmark_update_errors(db):
    """All titles succeed. Compare only the error lookup portion of the chapter update."""
    db.executescript(schema("libraryUpdateError", "getAllErrors"))
    lookup = query("libraryUpdateError", "getFirstMangaErrorId").replace(":mangaIds", "(?)")
    all_errors = query("libraryUpdateError", "getAllErrors")
    for size in (0, 200, TITLES):
        db.execute("DELETE FROM libraryUpdateError")
        db.executemany(query("libraryUpdateError", "upsert"),
                       ({"mangaId": i, "messageId": 1} for i in range(1, size + 1)))
        original, steps = {}, 0
        for manga_id in range(1, TITLES + 1):
            rows, count, _ = measure(db, lookup, (manga_id,))
            steps += count
            if rows:
                original[manga_id] = rows[0][0]
        rows, now, _ = measure(db, all_errors, ())
        assert original == {row[1]: row[0] for row in rows}
        print(f"Update error lookup: {size} previous errors; SELECTs {TITLES} -> 1; "
              f"VM steps {steps} -> {now}; equivalent error IDs")
# KMK <--


def benchmark_history_lookup(db):
    urls = [f"/chapter/{i}" for i in range(1, 101)]
    baseline = []
    steps = 0
    old_sql = query("chapters", "getChapterByUrlAndMangaId")
    columns = [col[0] for col in db.execute("SELECT * FROM chapters LIMIT 0").description]
    for url in urls:
        rows, count, _ = measure(db, old_sql, {"chapterUrl": url, "mangaId": TITLES})
        baseline.extend((row[columns.index("_id")], row[columns.index("url")]) for row in rows)
        steps += count
    sql = query("chapters", "getHistoryChapterIdsByMangaAndUrls").replace(":mangaId", "?").replace(":urls", "(" + ",".join("?" for _ in urls) + ")")
    rows, new_steps, _ = measure(db, sql, [TITLES] + urls)
    assert len(rows) == len(urls) and sorted(baseline) == sorted(rows)
    print(f"History chapter lookup: {len(urls)} -> 1 queries; VM steps {steps} -> {new_steps}; equivalent IDs")


if __name__ == "__main__":
    main()
