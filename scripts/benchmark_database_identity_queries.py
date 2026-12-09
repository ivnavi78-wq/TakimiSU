"""Compare legacy and migrated non-unique identity indexes on synthetic data; never open a user DB."""
import sqlite3
from test_database_restore_sql import ROOT, schema, query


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
    with sqlite3.connect(":memory:") as db:
        db.execute("PRAGMA foreign_keys = ON")
        db.executescript(schema("mangas", "getMangaById"))
        db.executescript(schema("chapters", "getChapterById"))
        # Recreate the old identity index layout before populating the fixture.
        db.executescript("""
            DROP INDEX idx_mangas_url_source;
            CREATE INDEX mangas_url_index ON mangas(url);
            DROP INDEX idx_chapters_manga_url;
            CREATE INDEX chapters_manga_id_index ON chapters(manga_id);
        """)
        db.executemany(
            """INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,
                viewer,chapter_flags,cover_last_modified,date_added)
                VALUES (?,?,?,'fixture',0,1,1,0,0,0,0)""",
            ((i, i % 20, f"/manga/{i // 20}") for i in range(1, 2001)),
        )
        db.executemany(
            """INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,
                chapter_number,source_order,date_fetch,date_upload)
                VALUES (?,?,?,'fixture',?,0,0,1,1,0,0)""",
            ((i, (i - 1) // 100 + 1, f"/chapter/{(i - 1) % 100}", i % 2)
             for i in range(1, 200001)),
        )
        db.commit()
        db.execute("ANALYZE")
        cases = [
            ("manga", query("mangas", "countMangaByUrlAndSource"),
             {"url": "/manga/50", "source": 0}),
            ("chapter", query("chapters", "getChapterByUrlAndMangaId"),
             {"chapterUrl": "/chapter/51", "mangaId": 1000}),
        ]
        baseline = [measure(db, sql, args) for _, sql, args in cases]
        migration = ROOT / "data/src/main/sqldelight/tachiyomi/migrations/50.sqm"
        before_pages = db.execute("PRAGMA page_count").fetchone()[0] - db.execute("PRAGMA freelist_count").fetchone()[0]
        db.executescript(migration.read_text(encoding="utf-8"))
        db.execute("ANALYZE")
        after_pages = db.execute("PRAGMA page_count").fetchone()[0] - db.execute("PRAGMA freelist_count").fetchone()[0]
        print(f"Used database pages: {before_pages} -> {after_pages}; page size {db.execute('PRAGMA page_size').fetchone()[0]} bytes")
        print(f"SQLite {sqlite3.sqlite_version}; 2,000 synthetic titles / 200,000 chapters")
        for (name, sql, args), before in zip(cases, baseline):
            after = measure(db, sql, args)
            assert before[0] == after[0] and len(after[0]) == 1, "Migration changed result"
            print(f"{name}: VM steps {before[1]} -> {after[1]}")
            print(f"  baseline: {before[2]}")
            print(f"  migrated: {after[2]}")
        benchmark_sync_comparison(db)


def benchmark_sync_comparison(db, title_count=2000):
    """Use actual SQLDelight query text and identical projections for both paths."""
    import time

    db.execute("CREATE TABLE IF NOT EXISTS excluded_scanlators(manga_id INTEGER, scanlator TEXT)")
    old_sql = query("chapters", "getChaptersByMangaId")
    new_sql = query("chapters", "getSyncChapterComparisonByMangaId")
    columns = ("url", "version", "read", "bookmark", "last_page_read")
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


if __name__ == "__main__":
    main()
