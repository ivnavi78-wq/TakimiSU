"""Disposable DB-05 benchmark. Requires Python 3.11+ and SQLite with dbstat on Linux."""
# KMK -->
import platform
import resource
import sqlite3
import tempfile
import time
from contextlib import closing
from pathlib import Path
from statistics import median

import benchmark_database_identity_queries as fixture
from benchmark_database_restore import connect
from reproduce_db11_commit_gap import parameters
from test_database_restore_sql import query

# Use the existing generator and distribution checks with the requested library size.
TITLES, CHAPTERS = 1813, 450_000
ROUNDS, STRIDE = 3, 25
LOOKUPS = (
    ("mangas", "countMangaByUrlAndSource", {"url": "/manga/50", "source": 0}),
    ("chapters", "getChapterByUrlAndMangaId", {"chapterUrl": "/chapter/51", "mangaId": 1000}),
)
OLD = ("mangas_url_index", "chapters_manga_id_index")
NEW = ("idx_mangas_url_source", "idx_chapters_manga_url")


def scalar(db, sql):
    return db.execute(sql).fetchone()[0]


def describe(db, names):
    db.execute("ANALYZE")
    db.commit()
    db_pages = scalar(db, "PRAGMA page_count") - scalar(db, "PRAGMA freelist_count")
    pages = [db.execute("SELECT count(*) FROM dbstat WHERE name=?", (name,)).fetchone()[0] for name in names]
    assert min(pages) > 0
    print(f"  used_pages={db_pages} index_pages={pages}")
    results = []
    for index, (table, key, args) in zip(names, LOOKUPS, strict=True):
        rows, steps, plan = fixture.measure(db, query(table, key), args)
        assert len(rows) == 1 and any(index in item for item in plan), plan
        print(f"  {key} steps={steps} plan={plan}")
        results.append(rows)
    return results


def duplicate_probes(db):
    # Replace the last owner's identity within an uncommitted transaction. Neither index may be UNIQUE.
    try:
        db.execute("UPDATE mangas SET source=0,url='/manga/50' WHERE _id=?", (TITLES,))
        db.execute("UPDATE chapters SET url='/chapter/51' WHERE manga_id=1000 AND url='/chapter/52'")
        assert db.execute(query(*LOOKUPS[0][:2]), LOOKUPS[0][2]).fetchone() == (2,)
        assert len(db.execute(query(*LOOKUPS[1][:2]), LOOKUPS[1][2]).fetchall()) == 2
        # A legacy edit still reserves its ID even if its owner has been removed.
        db.execute(query("mangas", "deleteById"), {"id": TITLES})
        largest = scalar(db, query("mangas", "highestMangaId"))
        assert largest == TITLES - 1
        db.execute(query("mangas", "insert"), parameters(max(largest, TITLES) + 1, "new"))
        assert scalar(db, query("mangas", "highestMangaId")) == TITLES + 1
    finally:
        db.rollback()


def changes():
    # Evenly spaced page edits across the whole table. Change the indexed URL for every fifth edit.
    defaults = dict(mangaId=None, url=None, name=None, scanlator=None, read=None, bookmark=None,
                    chapterNumber=None, sourceOrder=None, dateFetch=None, dateUpload=None, version=None,
                    isSyncing=None, memo=None, bookmarkVersion=None)
    for number, row in enumerate(range(1, CHAPTERS + 1, STRIDE)):
        yield dict(defaults, chapterId=row, lastPageRead=91, url=None if number % 5 else f"/changed/{row}")


def run_writes(source, path, page, mode, edits):
    with closing(connect(path, page)) as db:
        source.backup(db)
        assert scalar(db, "PRAGMA journal_mode=" + mode) == mode
        db.execute("PRAGMA synchronous=FULL")
        db.execute("PRAGMA cache_size=-8192")
        update = query("chapters", "update")
        start = time.perf_counter()
        with db:
            db.executemany(update, edits)
        committed = time.perf_counter()
        if mode == "wal":
            assert db.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchone() == (0, 0, 0)
        end = time.perf_counter()
    with closing(connect(path, page)) as db:
        assert scalar(db, "SELECT count(*) FROM chapters WHERE last_page_read=91") == len(edits)
        assert scalar(db, "SELECT count(*) FROM chapters WHERE url LIKE '/changed/%'") == len(edits) // 5
        assert scalar(db, "SELECT sum(version) FROM mangas") == len(edits)
        assert scalar(db, "SELECT sum(version) FROM chapters") == 2 * CHAPTERS + len(edits)
        assert not db.execute("PRAGMA foreign_key_check").fetchall()
        assert db.execute("PRAGMA integrity_check").fetchall() == [("ok",)]
    path.unlink()
    return round((committed - start) * 1000, 1), round((end - committed) * 1000, 1)


def compare(folder, page):
    edits = list(changes())
    assert len(edits) == 18_000
    print(f"page_bytes={page} updates={len(edits)} indexed_url_changes={len(edits) // 5}")
    with (closing(connect(folder / "old.db", page)) as old,
          closing(connect(folder / "new.db", page)) as new):
        fixture.prepare_source(old)
        fixture.check_distribution(old)
        before = describe(old, OLD)
        old.backup(new)
        # Migration 50 uses the project's transaction boundary. Do not time the fixture copy or ANALYZE.
        migration = fixture.ROOT / "data/src/main/sqldelight/tachiyomi/migrations/50.sqm"
        sql = "BEGIN IMMEDIATE;\n" + migration.read_text(encoding="utf-8") + "\nCOMMIT;"
        start = time.perf_counter()
        new.executescript(sql)
        print(f"  migration50_ms={(time.perf_counter() - start) * 1000:.1f}")
        assert describe(new, NEW) == before
        fixture.check_distribution(new)
        for db in (old, new):
            duplicate_probes(db)
        for mode in ("delete", "wal"):
            samples = {"prefix": [], "composite": []}
            for n in range(ROUNDS):
                # Alternate execution order and always start from fresh copies of the same rows.
                order = [("prefix", old), ("composite", new)]
                for name, db in order[::1 if n % 2 == 0 else -1]:
                    samples[name].append(run_writes(db, folder / "trial.db", page, mode, edits))
            for name, times in samples.items():
                writes, checkpoints = zip(*times)
                print(f"  {mode} {name} commit_ms={writes} median={median(writes)} checkpoint_ms={checkpoints}")


def main():
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    fixture.TITLES = TITLES
    assert fixture.CHAPTERS == CHAPTERS
    print(f"Python {platform.python_version()} SQLite {sqlite3.sqlite_version} {platform.system()} "
          f"{platform.machine()} titles={TITLES} chapters={CHAPTERS} rounds={ROUNDS}")
    for page in (4096, 16384):
        with tempfile.TemporaryDirectory(prefix="takimisu-db05-") as path:
            compare(Path(path), page)
    print("PASS distribution, query results, duplicate identities, ID reservation, trigger counts, "
          f"integrity and foreign keys. peak_rss_kib={resource.getrusage(resource.RUSAGE_SELF).ru_maxrss}")


if __name__ == "__main__":
    main()
# KMK <--
