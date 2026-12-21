"""Exercise the SQL side of a clean restore in disposable SQLite databases on Linux."""
# KMK -->
import argparse
import platform
import resource
import sqlite3
import sys
import tempfile
import time
from contextlib import closing
from pathlib import Path

from benchmark_database_identity_queries import (
    CHAPTERS, TITLES, check_distribution, create_tables, cumulative, migrate, prepare_source,
)
from test_database_restore_sql import query


def connect(path, page_size):
    db = sqlite3.connect(path)
    db.execute(f"PRAGMA page_size={page_size}")
    assert db.execute("PRAGMA page_size").fetchone() == (page_size,)
    db.execute("PRAGMA foreign_keys=ON")
    assert db.execute("PRAGMA foreign_keys").fetchone() == (1,)
    return db


def bindings(cursor, **aliases):
    """Convert SQL column names into SQLDelight argument names."""
    names = []
    for column, *_ in cursor.description:
        head, *parts = column.split("_")
        names.append(aliases.get(column, head + "".join(part.capitalize() for part in parts)))
    for row in cursor:
        yield dict(zip(names, row, strict=True))


def restore(source, target):
    # Read the backup queries one owner at a time, in ascending source row ID order.
    # Both source and destination start with consecutive IDs. Check this after reopening.
    titles = query("mangas", "getBackupMangasByIds").replace(":ids", "(?)")
    chapters = query("chapters", "getBackupChaptersByMangaIds").replace(":mangaIds", "(?)")
    insert_title = query("mangas", "insert")
    insert_chapter = query("chapters", "insert")
    for owner in range(1, TITLES + 1):
        title, = bindings(source.execute(titles, (owner,)), _id="newId", viewer="viewerFlags")
        rows = list(bindings(source.execute(chapters, (owner,))))
        assert len(rows) == cumulative(owner) - cumulative(owner - 1)
        if owner == TITLES:
            # Fail after all valid rows of the last title. No partial title may survive.
            try:
                with target:
                    target.execute(insert_title, title)
                    target.executemany(insert_chapter, rows)
                    target.execute(insert_chapter, dict(rows[-1], mangaId=owner + 1))
            except sqlite3.IntegrityError as failure:
                assert failure.sqlite_errorcode == sqlite3.SQLITE_CONSTRAINT_FOREIGNKEY
            else:
                raise AssertionError("Invalid child accepted")
            assert target.execute(titles, (owner,)).fetchone() is None
            assert target.execute(chapters, (owner,)).fetchone() is None
            assert target.execute("SELECT count(*) FROM chapters").fetchone() == (cumulative(owner - 1),)
        with target:
            target.execute(insert_title, title)
            target.executemany(insert_chapter, rows)


def check(db):
    check_distribution(db)
    assert db.execute("PRAGMA foreign_key_check").fetchall() == []
    assert db.execute("PRAGMA integrity_check").fetchall() == [("ok",)]


def verify(source, target):
    check(source)
    check(target)
    for table in ("mangas", "chapters"):
        select = f"SELECT * FROM {table} ORDER BY _id"
        for index, (a, b) in enumerate(zip(source.execute(select), target.execute(select), strict=True), 1):
            assert a == b, f"{table} differs at row {index}"


def main():
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--page-size", type=int, choices=(4096, 16384), default=4096)
    page_size = parser.parse_args().page_size
    print(f"Python {platform.python_version()} SQLite {sqlite3.sqlite_version} {platform.system()} "
          f"{platform.machine()} | {TITLES} titles, {CHAPTERS} chapters")
    with tempfile.TemporaryDirectory(prefix="takimisu-stress-") as directory:
        original = Path(directory) / "source.db"
        restored = Path(directory) / "restored.db"
        start = time.perf_counter()
        with closing(connect(original, page_size)) as source:
            prepare_source(source)
            populated = time.perf_counter()
            migrate(source)
        seeded = time.perf_counter()
        with (closing(connect(original, page_size)) as source,
              closing(connect(restored, page_size)) as target):
            create_tables(target)
            restore(source, target)
        written = time.perf_counter()
        with (closing(connect(original, page_size)) as source,
              closing(connect(restored, page_size)) as target):
            verify(source, target)
        end = time.perf_counter()
        print(f"seed={populated-start:.3f}s migration={seeded-populated:.3f}s restore+rollback+retry={written-seeded:.3f}s "
              f"reopen+verify={end-written:.3f}s total={end-start:.3f}s")
        peak = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
        unit = "bytes" if sys.platform == "darwin" else "KiB"
        print(f"source={original.stat().st_size}B restored={restored.stat().st_size}B "
              f"page={page_size}B peak_RSS={peak}{unit}")
        print("OK: failed last transaction rolled back, retry matched every value, "
              "both integrity checks and foreign keys passed")


if __name__ == "__main__":
    main()
# KMK <--
