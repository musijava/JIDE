# !/usr/bin/env python3
"""Verify or reproduce JIDE's pinned formatter/desugaring dependencies.

Normal builds are offline and never invoke this script. Run with Python -B.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request
import zipfile


JDT = Path(__file__).resolve().parent
REPO = JDT.parent.parent
DESUGAR = REPO / "libs" / "desugar"


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def expect(path, expected):
    if not path.is_file():
        raise ValueError("missing dependency: " + str(path))
    actual = sha256(path)
    if actual != expected:
        raise ValueError("SHA-256 mismatch for " + str(path) + ": " + actual)


def download(url, expected, output):
    if not url.startswith("https://"):
        raise ValueError("only HTTPS upstream downloads are supported: " + url)
    output.parent.mkdir(parents=True, exist_ok=True)
    print("Fetching " + output.name, flush=True)
    for attempt in range(3):
        try:
            with urllib.request.urlopen(url, timeout=30) as response, output.open("wb") as stream:
                shutil.copyfileobj(response, stream)
            break
        except OSError as error:
            if output.exists():
                output.unlink()
            if (isinstance(error, urllib.error.HTTPError)
                    and error.code < 500 and error.code != 429) or attempt == 2:
                raise
            print("Retrying " + output.name + ": " + str(error), file=sys.stderr, flush=True)
    expect(output, expected)


def read_manifest(directory):
    with (directory / "dependencies.json").open(encoding="utf-8") as stream:
        return json.load(stream)


def safe_member(name):
    path = Path(name)
    if path.is_absolute() or ".." in path.parts:
        raise ValueError("unsafe archive member: " + name)
    return path


def extract(jar, member, destination):
    safe_member(member)
    with zipfile.ZipFile(jar) as archive:
        data = archive.read(member)
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_bytes(data)


def documents(manifest, directory, fetch):
    for item in manifest.get("documents", []):
        target = directory / safe_member(item["file"])
        if fetch:
            download(item["upstream_url"], item["sha256"], target)
        else:
            expect(target, item["sha256"])


def upstream_jars(manifest, directory):
    for item in manifest["dependencies"]:
        download(item["upstream_url"], item["upstream_sha256"], directory / item["file"])


def verify_jdt(manifest, directory):
    expected = set()
    for item in manifest["dependencies"] + manifest.get("generated", []):
        path = directory / item["file"]
        expect(path, item["packaged_sha256"])
        expected.add(path.name)
    actual = {path.name for path in directory.glob("*.jar")}
    if actual != expected:
        raise ValueError("unexpected/missing formatter jars: " + str(sorted(actual ^ expected)))
    for item in manifest["dependencies"]:
        for member in item["embedded_license_files"]:
            relative = Path("licenses") / Path(item["file"]).stem / safe_member(member)
            with zipfile.ZipFile(directory / item["file"]) as archive:
                expected_data = archive.read(member)
            if (directory / relative).read_bytes() != expected_data:
                raise ValueError("upstream license differs: " + str(relative))
    documents(manifest, directory, False)


def verify_desugar(manifest, directory):
    for item in manifest["dependencies"]:
        expect(directory / item["file"], item["packaged_sha256"])
    for item in manifest.get("extracted", []):
        target = directory / safe_member(item["file"])
        expect(target, item["sha256"])
        with zipfile.ZipFile(directory / item["from_jar"]) as archive:
            if target.read_bytes() != archive.read(item["member"]):
                raise ValueError("extracted file differs: " + str(target))
    documents(manifest, directory, False)


def extract_jdt_licenses(manifest, directory):
    for item in manifest["dependencies"]:
        for member in item["embedded_license_files"]:
            target = directory / "licenses" / Path(item["file"]).stem / safe_member(member)
            extract(directory / item["file"], member, target)


def run_adapter(directory, check=False):
    command = [sys.executable, "-B", str(JDT / "adapt-android.py"), "--directory", str(directory)]
    if check:
        command.append("--check")
    environment = os.environ.copy()
    environment["TMPDIR"] = str(directory)
    environment["JAVA_TOOL_OPTIONS"] = (
        environment.get("JAVA_TOOL_OPTIONS", "")
        + " -Djava.io.tmpdir=" + str(directory) + " -XX:-UsePerfData"
    ).strip()
    subprocess.run(command, cwd=REPO, env=environment, check=True)


def publish(source, destination):
    for path in sorted(source.rglob("*")):
        if not path.is_file():
            continue
        target = destination / path.relative_to(source)
        target.parent.mkdir(parents=True, exist_ok=True)
        if target.is_file() and sha256(target) == sha256(path):
            continue
        shutil.copyfile(path, target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fetch", action="store_true", help="fetch pinned upstream files and reproduce jars")
    args = parser.parse_args()
    jdt = read_manifest(JDT)
    desugar = read_manifest(DESUGAR)
    expect(JDT.parent / "ecj.jar", jdt["existing_ecj_sha256"])
    expect(JDT / "adapt-android.py", jdt["adapter_sha256"])
    if not args.fetch:
        verify_jdt(jdt, JDT)
        verify_desugar(desugar, DESUGAR)
        run_adapter(JDT, check=True)
        print("Pinned JDT/desugaring artifacts, extracted licenses and Android adaptations verified.")
        return
    staging_root = REPO / ".build"
    staging_root.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="dependency-fetch-", dir=staging_root) as temporary:
        staging = Path(temporary)
        staged_jdt, staged_desugar = staging / "jdt", staging / "desugar"
        staged_jdt.mkdir()
        staged_desugar.mkdir()
        upstream_jars(jdt, staged_jdt)
        extract_jdt_licenses(jdt, staged_jdt)
        documents(jdt, staged_jdt, True)
        run_adapter(staged_jdt)
        verify_jdt(jdt, staged_jdt)
        run_adapter(staged_jdt, check=True)
        upstream_jars(desugar, staged_desugar)
        for item in desugar.get("extracted", []):
            extract(staged_desugar / item["from_jar"], item["member"], staged_desugar / item["file"])
        documents(desugar, staged_desugar, True)
        verify_desugar(desugar, staged_desugar)
        publish(staged_jdt, JDT)
        publish(staged_desugar, DESUGAR)
    print("Pinned JDT/desugaring dependencies reproduced and verified.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError) as error:
        print("Dependency verification failed: " + str(error), file=sys.stderr)
        sys.exit(1)
