#!/usr/bin/env python3
"""Publish the already verified APKs, reconciling uncertain GitHub responses."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time

REPO = os.environ["GH_REPO"]
SHA = os.environ["GITHUB_SHA"]
BRANCH = os.environ["GITHUB_REF_NAME"]
TAG = sys.argv[1]
FILES = {p.name: p for p in Path("release-apks").glob("*.apk")}
EXPECTED_NAMES = {
    f"TakimiSU-dev-{abi}.apk"
    for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64", "universal")
}


def command(*args):
    return subprocess.run(args, check=True, text=True, stdout=subprocess.PIPE).stdout


def retry_read(read):
    for attempt in range(3):
        try:
            return read()
        except subprocess.CalledProcessError:
            if attempt == 2:
                raise
            time.sleep(5 * (attempt + 1))


def reconcile(read, ready, mutate, label):
    # Re-read remote state before retrying a mutation: a 502 may follow success.
    for attempt in range(3):
        value = retry_read(read)
        if ready(value):
            return value
        try:
            mutate(value)
        except subprocess.CalledProcessError:
            print(f"Uncertain {label} response; checking remote state", flush=True)
        time.sleep(3 * (attempt + 1))
    value = retry_read(read)
    if not ready(value):
        raise RuntimeError(f"{label}: remote state not verified")
    return value


def tag_sha():
    output = command("git", "ls-remote", "--refs", "origin", f"refs/tags/{TAG}").strip()
    if not output:
        return None
    actual = output.split()[0]
    if actual != SHA:
        raise RuntimeError(f"{TAG} exists at a different commit; refusing to move it")
    return actual


def release():
    pages = json.loads(command("gh", "api", "--paginate", "--slurp", f"repos/{REPO}/releases?per_page=100"))
    matches = [item for page in pages for item in page if item["tag_name"] == TAG]
    if len(matches) > 1:
        raise RuntimeError("Multiple releases for tag")
    if matches and not matches[0]["prerelease"]:
        raise RuntimeError("Unexpected non-test release")
    return matches[0] if matches else None


def assets(release_id):
    return json.loads(command("gh", "api", f"repos/{REPO}/releases/{release_id}/assets?per_page=100"))


def digest(path):
    with path.open("rb") as stream:
        return "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    if set(FILES) != EXPECTED_NAMES:
        raise RuntimeError("Expected all five verified ABI APKs")
    expected = {name: (p.stat().st_size, digest(p)) for name, p in FILES.items()}
    if any(size <= 0 for size, _ in expected.values()):
        raise RuntimeError("Empty APK")
    reconcile(
        tag_sha, lambda value: value == SHA,
        lambda _: command("gh", "api", "-X", "POST", f"repos/{REPO}/git/refs",
                          "-f", f"ref=refs/tags/{TAG}", "-f", f"sha={SHA}"),
        "tag creation",
    )
    # Draft creation is not idempotent: a timeout can conceal a successful POST.
    # Never issue another create in the same run while the result is uncertain.
    notes = os.environ.get("TAKIMISU_RELEASE_NOTES", "").strip()
    number = TAG.rsplit("-", 1)[-1]
    body = f"{notes}\n\nTakimiSU dev {number} · {SHA[:9]}" if notes else (
        f"TakimiSU test build {number} · {BRANCH} · {SHA}"
    )
    current = retry_read(release)
    if current is None:
        try:
            command("gh", "api", "-X", "POST", f"repos/{REPO}/releases",
                    "-f", f"tag_name={TAG}", "-f", f"target_commitish={SHA}",
                    "-F", "draft=true", "-F", "prerelease=true",
                    "-f", f"name=TakimiSU test build {TAG.rsplit('-', 1)[-1]}",
                    "-f", f"body={body}")
        except subprocess.CalledProcessError:
            print("Uncertain draft creation; polling without another POST", flush=True)
        for attempt in range(5):
            time.sleep(3 * (attempt + 1))
            current = retry_read(release)
            if current is not None:
                break
        if current is None:
            raise RuntimeError("Draft creation not confirmed; inspect remote state before retry")
    release_id = current["id"]

    def check_asset(name, remote):
        matches = [item for item in remote if item["name"] == name]
        if not matches:
            return False
        if len(matches) != 1:
            raise RuntimeError(f"Duplicate asset: {name}")
        item = matches[0]
        size, checksum = expected[name]
        if item["state"] == "uploaded" and item["size"] == size and item.get("digest") == checksum:
            return True
        # Do not overwrite an uploaded asset or delete an incomplete one automatically.
        raise RuntimeError(f"Asset not verifiable: {name}; inspect draft before retry")

    def verify_all():
        remote = retry_read(lambda: assets(release_id))
        if {item["name"] for item in remote} != EXPECTED_NAMES:
            raise RuntimeError("Release asset set incomplete or unexpected")
        if not all(check_asset(name, remote) for name in FILES):
            raise RuntimeError("Release asset verification failed")

    if current["draft"]:
        for name, path in sorted(FILES.items()):
            def upload(_):
                state = retry_read(release)
                if state is None or state["id"] != release_id or not state["draft"]:
                    raise RuntimeError("Release changed during upload; refusing mutation")
                command("gh", "release", "upload", TAG, str(path))
            reconcile(lambda: assets(release_id), lambda remote: check_asset(name, remote), upload, name)
        verify_all()
        retry_read(tag_sha)
        current = reconcile(
            release, lambda value: value is not None and value["id"] == release_id and not value["draft"],
            lambda value: command("gh", "release", "edit", TAG, "--draft=false", "--prerelease")
            if value is not None and value["id"] == release_id and value["draft"]
            else (_ for _ in ()).throw(RuntimeError("Release changed before publication")),
            "publication",
        )
    verify_all()
    if retry_read(tag_sha) != SHA:
        raise RuntimeError("Missing verified tag")
    print(f"Verified published test update {TAG} at {SHA}")


if __name__ == "__main__":
    main()
