"""Find typed preferenceStore declarations in production Kotlin. Read source only, never device values."""
import re
import subprocess
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
INVENTORY = "app/src/test/resources/backup/preference-inventory.txt"
GET = re.compile(
    r"\bpreferenceStore\s*\.\s*get\w+(?:<[^()]*?>)?\(\s*(?:key\s*=\s*)?"
    r"(?:(?:Preference\.)?(privateKey|appStateKey)\()?\s*([^,)\n]+)"
)
VALUE = re.compile(
    r'\bval\s+(\w+)(?:\s*:\s*String)?\s*=\s*(?:Preference\.(appStateKey|privateKey)\(\s*)?"([^"\n]+)"'
)
# Adapters for existing keys. These iterate maps or transform keys, not declarations.
ADAPTERS = {
    ("TakimiBackupManager", "k"), ("MigrateUtils", "key"), ("MigrateUtils", "newKey(key"),
    ("SourceRadar", "key"), ("PreferenceRestorer", "key"),
    ("RemoveUpdateCheckerJobsMigration", '"${key}_v2"'),
}
# Explicitly handle the small set of getter functions that compute the key from a service ID.
FUNCTIONS = {
    ("ConnectionsPreferences", "connectionsUsername(sync.id"): "connectionsUsername",
    ("ConnectionsPreferences", "connectionsPassword(sync.id"): "connectionsPassword",
    ("ConnectionsPreferences", "connectionsToken(sync.id"): "connectionsToken",
    ("ExtensionInstallerPreference", "key("): "key",
}


def inventory(root=ROOT):
    paths = subprocess.check_output(["git", "ls-files", "-z"], cwd=root).decode().split("\0")
    constants = defaultdict(dict)
    functions = {}
    calls = set()
    for path in paths:
        if not re.search(r"/src/(?:main|commonMain|androidMain)/.*\.kt$", path):
            continue
        source = root / path
        text = re.sub(r"(?m)^\s*//.*$", "", source.read_text(encoding="utf-8"))
        for name, value in re.findall(r'\bfun\s+(\w+)\([^()]*\)\s*=\s*"([^"\n]+)"', text):
            if name in FUNCTIONS.values():
                functions[source.stem, name] = value.replace("$syncId", "1")
        for name, wrap, value in VALUE.findall(text):
            constants[name][source.stem] = wrap, value
        for wrap, arg in GET.findall(text):
            calls.add((source.stem, wrap, arg.strip()))
    result = set()
    for owner, wrap, arg in sorted(calls):
        if (owner, arg) in ADAPTERS:
            continue
        if (owner, arg) in FUNCTIONS:
            key = functions[owner, FUNCTIONS[owner, arg]]
        elif arg.startswith('"') and arg.endswith('"'):
            key = arg[1:-1]
        else:
            qualifier, _, name = arg.rpartition(".")
            values = constants[name]
            if qualifier or owner in values:
                ref_wrap, key = values[qualifier or owner]
            elif len(values) == 1:
                ref_wrap, key = next(iter(values.values()))
            else:
                raise ValueError(f"Review unresolved preference in {owner}: {arg}")
            wrap = wrap or ref_wrap
        key = re.sub(r"\$\{(?:tracker\.id|id|name\.lowercase\(Locale\.US\))\}", "1", key)
        if not re.fullmatch(r"[A-Za-z0-9_.-]+", key):
            raise ValueError(f"Review dynamic key in {owner}: {arg}")
        result.add((wrap or "plain", key))
    return result


def main():
    actual = inventory()
    expected = set()
    for line in (ROOT / INVENTORY).read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        _, wrapper, key = line.split()
        if (wrapper, key) in expected:
            raise ValueError("Duplicate expected preference: " + key)
        expected.add((wrapper, key))
    if actual != expected:
        raise ValueError(f"Review added {sorted(actual - expected)} and removed {sorted(expected - actual)}")
    print(f"Checked {len(expected)} typed preference keys and templates against the JVM transfer fixture.")


if __name__ == "__main__":
    main()
