"""Compare candidate non-unique identity indexes on synthetic data; never open a user DB."""
import sqlite3
from test_database_restore_sql import schema, query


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
        # Candidates are evaluated only in memory; do not modify production schema here.
        db.executescript("""
            CREATE INDEX candidate_mangas_url_source ON mangas(url,source);
            CREATE INDEX candidate_chapters_manga_url ON chapters(manga_id,url);
            ANALYZE;
        """)
        print(f"SQLite {sqlite3.sqlite_version}; 2,000 synthetic titles / 200,000 chapters")
        for (name, sql, args), before in zip(cases, baseline):
            after = measure(db, sql, args)
            assert before[0] == after[0] and len(after[0]) == 1, "Candidate changed result"
            print(f"{name}: VM steps {before[1]} -> {after[1]}")
            print(f"  baseline: {before[2]}")
            print(f"  candidate: {after[2]}")


if __name__ == "__main__":
    main()
