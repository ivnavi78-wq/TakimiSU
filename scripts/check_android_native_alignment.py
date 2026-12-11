#!/usr/bin/env python3
"""Check 16 KiB ELF alignment in merged Android libraries, AARs and APKs."""

import argparse
import struct
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile

PAGE_SIZE = 16 * 1024
ANDROID_64_BIT_ABIS = {"arm64-v8a", "x86_64"}


def check_elf(stream):
    header = stream.read(64)
    if len(header) != 64 or header[:6] != b"\x7fELF\x02\x01":
        return "expected a little-endian ELF64 header"
    program_offset = struct.unpack_from("<Q", header, 32)[0]
    entry_size, entry_count = struct.unpack_from("<HH", header, 54)
    if entry_size < 56 or entry_count == 0:
        return "missing ELF program headers"

    stream.seek(program_offset)
    load_segments = 0
    for _ in range(entry_count):
        entry = stream.read(entry_size)
        if len(entry) != entry_size:
            return "incomplete ELF program headers"
        if struct.unpack_from("<I", entry)[0] != 1:  # PT_LOAD
            continue
        load_segments += 1
        offset, address = struct.unpack_from("<QQ", entry, 8)
        alignment = struct.unpack_from("<Q", entry, 48)[0]
        if alignment < PAGE_SIZE or alignment & (alignment - 1) or (address - offset) % alignment:
            return f"PT_LOAD alignment {alignment} at offset {offset:#x}"
    return None if load_segments else "no loadable ELF segments"


def check_zip_alignment(archive_stream, entry):
    if entry.compress_type != ZIP_STORED:
        return None
    archive_stream.seek(entry.header_offset)
    header = archive_stream.read(30)
    if len(header) != 30 or header[:4] != b"PK\x03\x04":
        return "invalid ZIP local header"
    name_length, extra_length = struct.unpack_from("<HH", header, 26)
    data_offset = entry.header_offset + 30 + name_length + extra_length
    return f"uncompressed ZIP entry starts at {data_offset:#x}" if data_offset % PAGE_SIZE else None


def native_library(path):
    return path.suffix == ".so" and path.parent.name in ANDROID_64_BIT_ABIS


def check_path(path):
    if path.is_dir():
        for library in sorted(path.rglob("*.so")):
            if native_library(library):
                with library.open("rb") as stream:
                    yield str(library.relative_to(path)), check_elf(stream)
        return

    with path.open("rb") as archive_stream, ZipFile(archive_stream) as archive:
        for entry in archive.infolist():
            library = Path(entry.filename)
            if library.parts[0] not in {"lib", "jni"} or not native_library(library):
                continue
            with archive.open(entry) as stream:
                problem = check_elf(stream)
            if not problem and path.suffix == ".apk":
                problem = check_zip_alignment(archive_stream, entry)
            yield entry.filename, problem


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paths", type=Path, nargs="+")
    parser.add_argument("--expect-abi", choices=sorted(ANDROID_64_BIT_ABIS), action="append", default=[])
    arguments = parser.parse_args()

    failures = 0
    for path in arguments.paths:
        results = list(check_path(path))
        found = {Path(library).parent.name for library, _ in results}
        for missing in sorted(set(arguments.expect_abi) - found):
            print(f"{path}: missing {missing} libraries")
            failures += 1
        if not results:
            print(f"{path}: no 64-bit Android libraries")
            failures += 1
        for library, error in results:
            if error:
                print(f"{path}: {library}: {error}")
                failures += 1
        print(f"{path}: checked {len(results)} 64-bit libraries")
    return int(bool(failures))


if __name__ == "__main__":
    raise SystemExit(main())
