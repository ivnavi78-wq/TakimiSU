"""Verify the built application independently of Gradle plugin and source-set choices."""
import re
import subprocess
import sys
import zipfile
from pathlib import Path

APK = Path(sys.argv[1])
GRAPH = Path(sys.argv[2])
AAPT = Path(sys.argv[3])
SDK = re.compile(r"(?:com[./]google[./]firebase[./:](?:firebase-)?(?:analytics|crashlytics)|"
                 r"com[./]google[./]android[./]gms[./:](?:play-services-)?measurement|"
                 r"com[./]crashlytics[./]|mihon[./]telemetry[./])", re.I)


def verify(section, value):
    found = SDK.search(value)
    if found:
        raise SystemExit(f"Unexpected analytics or crash reporter in {section}: {found[0]}")


graph = GRAPH.read_text()
configuration = sys.argv[4] if len(sys.argv) > 4 else "debugRuntimeClasspath"
if configuration not in ("debugRuntimeClasspath", "devReleaseRuntimeClasspath"):
    raise SystemExit("Unrecognized runtime configuration")
if configuration not in graph or "androidx.work:work-runtime" not in graph or " FAILED" in graph:
    raise SystemExit("Incomplete runtime dependency tree")
verify(configuration, graph)
manifest = subprocess.check_output(
    [str(AAPT), "dump", "xmltree", str(APK), "--file", "AndroidManifest.xml"], text=True,
)
if "android.permission.INTERNET" not in manifest or "application" not in manifest:
    raise SystemExit("Unexpected manifest input")
verify("packaged manifest", manifest)
with zipfile.ZipFile(APK) as archive:
    dex = [name for name in archive.namelist() if re.fullmatch(r"classes[0-9]*\.dex", name)]
    if not dex:
        raise SystemExit("Application DEX missing")
    for name in dex:
        verify(name, archive.read(name).decode("latin1"))
print(f"No Firebase Analytics, Crashlytics, measurement or legacy telemetry module in {configuration} graph, manifest or {len(dex)} DEX files")
