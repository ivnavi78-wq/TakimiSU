"""DB-11 pre-journal failure model only. Does not exercise the schema 53 recovery path. Use disposable files, SQLDelight SQL and abrupt child exits on Linux.

The filesystem operation models AtomicFile with fsync + replace. Android, SQLCipher and
runtime callbacks are not invoked. --require-consistency exits nonzero on a split state.
"""
# KMK -->
import argparse
import json
import os
import sqlite3
import tempfile
from contextlib import closing
from pathlib import Path

from test_database_restore_sql import query, schema

STOPS = {"before-rename": 70, "before-commit": 71, "after-commit": 72}
CASES = ("new", "existing", "edit-only", "clear-only", "same-owner", "other-owner")
LOCAL = {1: ("local", 100)}


def encode(entries):
    def compact(value):
        return json.dumps(value, separators=(",", ":"))

    # Match CustomMangaRepositoryImpl.MangaList and its unowned revision record.
    rows = [dict(id=i, title=title) for i, (title, _) in entries.items() if title is not None]
    clocks = [dict(id=i, modifiedAtMillis=clock, cleared=title is None)
              for i, (title, clock) in entries.items()]
    rows.append(dict(title="takimisu.custom-revisions.v1", description=compact(clocks)))
    return compact(dict(mangas=rows)).encode()


def publish(folder, entries, stop_before_rename=False):
    staged = folder / "edits.json.new"
    with staged.open("wb") as stream:
        stream.write(encode(entries))
        stream.flush()
        os.fsync(stream.fileno())
    if stop_before_rename:
        os._exit(STOPS["before-rename"])
    os.replace(staged, folder / "edits.json")


def parameters(owner, title):
    return dict(newId=owner, mangaId=owner, source=1, url=f"/{owner}", title=title,
                artist=None, author=None, description=None, genre=None, status=0, thumbnailUrl=None,
                favorite=1, lastUpdate=0, nextUpdate=0, initialized=1, viewerFlags=0, viewer=0,
                chapterFlags=0, coverLastModified=0, dateAdded=0, updateStrategy=0,
                calculateInterval=0, version=1, notes="", memo=b"{}", isSyncing=1)


def connect(path):
    db = sqlite3.connect(path)
    db.execute("PRAGMA foreign_keys=ON")
    # Reproduce two changes within one timestamp tick deterministically.
    db.create_function("strftime", 2, lambda fmt, now: "1700000000")
    return db


def state(db):
    return tuple(tuple(db.execute(f"SELECT * FROM {table} ORDER BY _id")) for table in ("mangas", "chapters"))


def apply_sql(db, case):
    owner = 2 if case == "new" else 1
    if case == "new":
        db.execute(query("mangas", "insert"), parameters(owner, "changed"))
    else:
        title = "changed" if case == "existing" else "original"
        db.execute(query("mangas", "update"), parameters(owner, title))
    if case in ("new", "existing"):
        db.execute(query("chapters", "insert"), dict(
            mangaId=owner, url="/c", name="chapter", scanlator=None, read=0, bookmark=1,
            lastPageRead=0, chapterNumber=1, sourceOrder=0, dateFetch=0, dateUpload=0,
            version=1, memo=b"{}", bookmarkVersion=0,
        ))
    for table in ("mangas", "chapters"):
        db.execute(query(table, "resetIsSyncingForManga"), {"mangaId": owner})


def exercise(folder, journal, case, stop):
    path = folder / "library.db"
    with closing(connect(path)) as db:
        assert db.execute("PRAGMA journal_mode=" + journal).fetchone()[0] == journal
        db.executescript(schema("mangas", "getMangaById"))
        db.executescript(schema("chapters", "getChapterById"))
        db.execute(query("mangas", "insert"), parameters(1, "original"))
        if case == "other-owner":
            db.execute(query("mangas", "insert"), parameters(2, "second"))
        db.execute("UPDATE mangas SET title=title WHERE _id=1")
        db.commit()
        previous = state(db)
        apply_sql(db, case)
        committed = state(db)
        db.rollback()
    publish(folder, LOCAL)
    incoming = LOCAL.copy()
    incoming[2 if case == "new" else 1] = (None if case == "clear-only" else "incoming", 200)
    # Serialize the local writer after the import's file publication, before SQL commit.
    later = {}
    if case in ("same-owner", "other-owner") and stop != "before-rename":
        later[1 if case == "same-owner" else 2] = ("manual", 300)
    pid = os.fork()
    if pid == 0:
        db = connect(path)
        db.execute("BEGIN IMMEDIATE")
        apply_sql(db, case)
        publish(folder, incoming, stop == "before-rename")
        if later:
            publish(folder, incoming | later)
        if stop == "before-commit":
            os._exit(STOPS[stop])
        db.commit()
        os._exit(STOPS[stop])
    assert os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1]) == STOPS[stop]
    with closing(connect(path)) as db:
        assert db.execute("PRAGMA integrity_check").fetchall() == [("ok",)]
        assert db.execute("PRAGMA foreign_key_check").fetchall() == []
        observed = state(db)
    actual = (folder / "edits.json").read_bytes()
    assert observed == (committed if stop == "after-commit" else previous)
    assert actual == encode((LOCAL if stop == "before-rename" else incoming) | later)
    assert (folder / "edits.json.new").exists() == (stop == "before-rename")
    wanted = encode((incoming if stop == "after-commit" else LOCAL) | later)
    return (observed, actual), wanted


def main():
    if not __debug__:
        raise RuntimeError("Assertions must be enabled")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--require-consistency", action="store_true")
    args = parser.parse_args()
    gaps = pairs = runs = 0
    for journal in ("delete", "wal"):
        for case in CASES:
            results = {}
            for stop in STOPS:
                with tempfile.TemporaryDirectory(prefix="db11-") as tmp:
                    actual, wanted = exercise(Path(tmp), journal, case, stop)
                results[stop] = actual, wanted
                runs += 1
                if actual[1] != wanted:
                    gaps += 1
                    print(f"SPLIT {journal} {case} {stop}")
            before, before_wanted = results["before-commit"]
            after, after_wanted = results["after-commit"]
            if before == after and before_wanted != after_wanted:
                pairs += 1
                print(f"AMBIGUOUS {journal} {case} before-commit / after-commit")
    print(f"SQLite {sqlite3.sqlite_version} exits={runs} splits={gaps} ambiguous_pairs={pairs}")
    if args.require_consistency and gaps:
        raise SystemExit("Unresolved cross-store states")


if __name__ == "__main__":
    main()
# KMK <--
