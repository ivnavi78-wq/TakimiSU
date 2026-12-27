"""Run the production custom-edit repository on Linux with temporary Context and AtomicFile adapters."""
# KMK -->
import os
import re
import resource
import sqlite3
import subprocess
import tempfile
from contextlib import closing
from pathlib import Path

from reproduce_db11_commit_gap import parameters
from test_database_restore_sql import ROOT, SQL, query, schema

# Local filesystem only. The production repository owns serialization, digest checks, journal
# recovery and FileDescriptor.sync(). No simulated Android lifecycle or power-loss guarantee.
CONTEXT = """
package android.content
class Context(private val folder: java.io.File) {
    fun getExternalFilesDir(type: String?): java.io.File = folder
}
"""
ATOMIC_FILE = """
package android.util
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class AtomicFile(val baseFile: File) {
    companion object { var publishedBytes = 0L }
    private val stage = File(baseFile.path + ".new")
    fun openRead() = baseFile.inputStream()
    fun startWrite() = stage.outputStream()
    fun failWrite(output: FileOutputStream) { output.close(); stage.delete() }
    fun finishWrite(output: FileOutputStream) {
        output.close()
        Files.move(stage.toPath(), baseFile.toPath(), StandardCopyOption.ATOMIC_MOVE,
                   StandardCopyOption.REPLACE_EXISTING)
        publishedBytes += baseFile.length()
    }
}
"""


def compile_probe(folder, cp):
    context, adapter = folder / "Context.kt", folder / "AtomicFile.kt"
    context.write_text(CONTEXT, encoding="utf-8")
    adapter.write_text(ATOMIC_FILE, encoding="utf-8")
    output = folder / "classes"
    data = ROOT / "data/src/main/java/tachiyomi/data/manga"
    domain = ROOT / "domain/src/main/java/tachiyomi/domain/manga"
    subprocess.run([
        "java", "-Xmx384m", "-XX:ActiveProcessorCount=2", "-cp", cp,
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17", "-no-stdlib", "-no-reflect",
        "-Xplugin=" + os.environ["DB11_PLUGIN"], "-classpath", cp, "-d", output,
        context, adapter, data / "CustomMangaRepositoryImpl.kt", data / "EditRestoreJournal.kt",
        domain / "model/CustomMangaInfo.kt", domain / "repository/CustomMangaRepository.kt",
        domain / "interactor/SetCustomMangaInfo.kt",
        ROOT / "scripts/BenchmarkCustomEdits.kt",
    ], check=True, timeout=120)
    return str(output) + os.pathsep + cp


def probe(cp, folder, action, *args):
    result = subprocess.run(
        ["java", "-Xmx192m", "-XX:ActiveProcessorCount=2", "-cp", cp,
         "BenchmarkCustomEditsKt", folder, action, *args],
        text=True, stdout=subprocess.PIPE, timeout=150,
    )
    assert result.returncode == (71 if action == "prepare" else 0), result
    return result.stdout.strip()


def initialize(db, mode, title):
    assert db.execute("PRAGMA journal_mode=" + mode).fetchone()[0] == mode
    db.executescript(schema("mangas", "getMangaById"))
    if title == "original":
        db.executescript((SQL.parent / "migrations/52.sqm").read_text(encoding="utf-8"))
        old = db.execute(query("editReceipt", "readReceipt")).fetchone()
        db.executescript((SQL.parent / "migrations/53.sqm").read_text(encoding="utf-8"))
        assert db.execute(query("editReceipt", "readReceipt")).fetchone() == old
    else:
        db.executescript(schema("editReceipt", "readOwner"))
    db.execute(query("mangas", "insert"), parameters(1, title))
    db.commit()
    return db.execute(query("editReceipt", "readReceipt")).fetchone()[0]


def check_repeat_upgrade(cp, parent):
    # The OS can restore a 219 SQLite snapshot independently of the external edits directory.
    migration = (SQL.parent / "migrations/53.sqm").read_text(encoding="utf-8")
    for kind in ("initial", "restored"):
        folder = parent / f"repeat-{kind}"
        folder.mkdir()
        edit = folder / "edits.json"
        original = b'{"mangas":[{"id":1,"title":"old"}]}'
        edit.write_bytes(original)
        binding = folder / "edits.json.owner"
        with closing(sqlite3.connect(":memory:")) as old:
            old.executescript((SQL.parent / "migrations/52.sqm").read_text(encoding="utf-8"))
            if kind == "restored":
                old.execute("UPDATE local_edit_receipt SET receipt='e6cadff4-c9b2-4d46-b664-8ef3a8cb798e'")
            old.commit()
            receipt = old.execute(query("editReceipt", "readReceipt")).fetchone()[0]
            for attempt in range(2):
                with closing(sqlite3.connect(folder / "library.db")) as db:
                    old.backup(db)
                    db.executescript(migration)
                    owner = db.execute(query("editReceipt", "readOwner")).fetchone()[0]
                    assert owner == receipt.replace("-", "").lower() and len(owner) == 32
                    assert db.execute(query("editReceipt", "readReceipt")).fetchone() == (receipt,)
                    assert db.execute("PRAGMA integrity_check").fetchall() == [("ok",)]
                    if attempt:
                        assert binding.read_text() == owner
                    assert probe(cp, folder, "open", receipt, owner) == "receipt_calls=0 reserved=1 title=old"
                    assert binding.read_text() == owner and edit.read_bytes() == original
        print(f"repeat_upgrade={kind} stable_owner=true preserved_receipt=true")


def check_recovery(cp, parent, mode, commit):
    folder = parent / f"{mode}-{commit}"
    folder.mkdir()
    edit = folder / "edits.json"
    edit.write_text('{"mangas":[{"id":1,"title":"old"}]}', encoding="utf-8")
    with (closing(sqlite3.connect(folder / "library.db")) as db,
          closing(sqlite3.connect(folder / "other.db")) as other):
        before = initialize(db, mode, "original")
        foreign = initialize(other, mode, "unrelated")
        owner = db.execute(query("editReceipt", "readOwner")).fetchone()[0]
        alien = other.execute(query("editReceipt", "readOwner")).fetchone()[0]
        assert owner != alien and len(owner) == len(alien) == 32
        other.execute("UPDATE mangas SET source=7, url='/foreign/1' WHERE _id=1")
        other.commit()
        assert other.execute("SELECT source, url FROM mangas WHERE _id=1").fetchone() == (7, "/foreign/1")
        assert db.execute("SELECT source, url FROM mangas WHERE _id=1").fetchone() == (1, "/1")
        after = db.execute("SELECT lower(hex(randomblob(16)))").fetchone()[0]
        # This process owns SQLite. The separate JVM exits immediately after staging the edit.
        assert db.execute(query("editReceipt", "advance"), {"expected": before, "replacement": after}).rowcount == 1
        probe(cp, folder, "prepare", before, after, owner)
        db.commit() if commit else db.rollback()
        receipt = db.execute(query("editReceipt", "readReceipt")).fetchone()[0]
        assert receipt == (after if commit else before)
        assert db.execute("PRAGMA integrity_check").fetchall() == [("ok",)]
        journal = folder / "edits.json.restore"
        binding = folder / "edits.json.owner"
        assert db.execute(query("editReceipt", "readOwner")).fetchone()[0] == binding.read_text() == owner
        pending = edit.read_bytes(), journal.read_bytes(), binding.read_bytes()
        blocked = "receipt_calls=0 reserved=null title=blocked"
        # Vary just one credential at a time. Neither mismatch may consume the journal.
        assert probe(cp, folder, "open", foreign, owner) == "receipt_calls=1 reserved=null title=blocked"
        assert probe(cp, folder, "open", receipt, alien) == blocked
        assert pending == (edit.read_bytes(), journal.read_bytes(), binding.read_bytes())
        expected = "new" if commit else "old"
        assert probe(cp, folder, "open", receipt, owner) == f"receipt_calls=1 reserved=1 title={expected}"
        assert not journal.exists()
        recovered = edit.read_bytes(), binding.read_bytes()
        unrelated = probe(cp, folder, "open", foreign, alien)
        assert unrelated == blocked and recovered == (edit.read_bytes(), binding.read_bytes())
        stable = f"receipt_calls=0 reserved=1 title={expected}"
        assert probe(cp, folder, "open", receipt, owner) == stable
        if not commit:
            staged = binding.with_suffix(".owner.new")
            binding.rename(staged)
            assert probe(cp, folder, "open", receipt, alien) == blocked
            assert staged.read_text() == owner and not binding.exists()
            assert probe(cp, folder, "open", receipt, owner) == stable
            # An incomplete owner file is evidence, never a fresh legacy installation.
            binding.write_text(owner[:11])
            assert probe(cp, folder, "open", receipt, owner) == blocked
            assert binding.read_text() == owner[:11] and edit.read_bytes() == recovered[0]
            binding.write_bytes(recovered[1])
            assert probe(cp, folder, "open", receipt, owner) == stable
        print(f"mode={mode} commit={commit} pending_foreign=blocked recovered={expected} "
              f"foreign_without_journal=[{unrelated}]")


def legacy_high_watermark():
    driver = ROOT / "data/src/main/java/tachiyomi/data/AndroidDatabaseHandler.kt"
    sql = re.search(r'"(SELECT coalesce\(max\(seq\).*?sqlite_sequence.*?)"', driver.read_text(encoding="utf-8")).group(1)
    with closing(sqlite3.connect(":memory:")) as db:
        db.execute("CREATE TABLE mangas(_id INTEGER PRIMARY KEY AUTOINCREMENT)")
        assert db.execute(sql).fetchone() == (0,)
        db.execute("INSERT INTO mangas VALUES (200)")
        db.execute("DELETE FROM mangas")
        return db.execute(sql).fetchone()[0]


def main():
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    with tempfile.TemporaryDirectory(prefix="takimisu-db11-") as path:
        root = Path(path)
        cp = compile_probe(root, os.environ["DB11_CP"])
        bench = root / "bench"
        bench.mkdir()
        sequence = legacy_high_watermark()
        assert sequence == 200
        print(probe(cp, bench, "bench", str(sequence)))
        check_repeat_upgrade(cp, root)
        for mode in ("delete", "wal"):
            for commit in (False, True):
                check_recovery(cp, root, mode, commit)
        print(f"PASS pending journal guards and recovery, max_child_rss_kib={resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss}")


if __name__ == "__main__":
    main()
# KMK <--
