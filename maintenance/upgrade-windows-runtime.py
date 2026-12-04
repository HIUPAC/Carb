"""Prepare an unsigned versioned Windows runtime from a verified Carb portable release.

Usage: python maintenance/upgrade-windows-runtime.py <previous-portable.zip> <new-version>
The existing Electron repacker needs Node and its PE resource-editing dependencies.
"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import struct
import subprocess
import tempfile
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]
VERSION = r"[0-9]+\.[0-9]+\.[0-9]+"


def version_parts(value):
    if not re.fullmatch(VERSION, value) or any(int(part) > 65535 for part in value.split(".")):
        raise ValueError(f"Invalid Windows version {value}")
    return tuple(map(int, value.split(".")))


def read_package(archive):
    with archive.open("rb") as reader:
        prefix = reader.read(16)
        uint_size, header_size, _, json_size = struct.unpack("<IIII", prefix)
        if uint_size != 4 or json_size > header_size - 8:
            raise ValueError("Unexpected Electron archive header")
        entry = json.loads(reader.read(json_size))["files"]["package.json"]
        reader.seek(8 + header_size + int(entry["offset"]))
        package = reader.read(entry["size"])
        if hashlib.sha256(package).hexdigest() != entry["integrity"]["hash"]:
            raise ValueError("Invalid package.json in source archive")
        return package.decode("utf-8")


def extract_release(source, expected_root, destination):
    with ZipFile(source) as archive:
        for entry in archive.infolist():
            path = PurePosixPath(entry.filename)
            if (not path.parts or path.parts[0] != expected_root or ".." in path.parts
                    or "\\" in entry.filename or ":" in entry.filename
                    or stat.S_ISLNK(entry.external_attr >> 16)):
                raise ValueError(f"Unexpected portable archive path {entry.filename}")
            if entry.is_dir():
                continue
            output = destination.joinpath(*path.parts[1:])
            output.parent.mkdir(parents=True, exist_ok=True)
            with archive.open(entry) as reader, output.open("xb") as writer:
                shutil.copyfileobj(reader, writer)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("version")
    args = parser.parse_args()
    match = re.fullmatch(rf"Carb-({VERSION})-win-x64-portable\.zip", args.archive.name)
    if not match:
        parser.error("Expected an official Carb portable filename")
    previous = match.group(1)
    if version_parts(args.version) <= version_parts(previous):
        parser.error("The new version must be newer than the archive")
    sidecar = ROOT / "release" / (args.archive.name + ".sha256")
    checksum, archive_name = sidecar.read_text(encoding="utf-8-sig").split()
    if archive_name != args.archive.name:
        raise ValueError("The release checksum names a different archive")
    build = ROOT / ".build"
    build.mkdir(exist_ok=True)
    final = build / f"Carb-{args.version}"
    if final.exists():
        raise FileExistsError(final)

    with tempfile.TemporaryDirectory(prefix="windows-upgrade-", dir=build) as staging:
        workspace = Path(staging)
        payload = workspace / "payload"
        with args.archive.open("rb") as source:
            if hashlib.file_digest(source, "sha256").hexdigest() != checksum.lower():
                raise ValueError("Portable release SHA-256 did not match the repository checksum")
            source.seek(0)
            extract_release(source, f"Carb-{previous}", payload)

        asar = payload / "resources" / "app.asar"
        exe = payload / "Carb.exe"
        text = read_package(asar)
        package = json.loads(text)
        if package["version"] != previous or package["productName"] != "Carb":
            raise ValueError("Unexpected source package identity")
        # Preserve formatting and dependencies of the original Electron package.
        pattern = r'(?m)^(  "version":\s*")' + re.escape(previous) + r'(",?\s*)$'
        updated, count = re.subn(pattern, lambda m: m[1] + args.version + m[2], text)
        if count != 1:
            raise ValueError("Could not replace the root version field")
        overlay = workspace / "asar-overlay"
        overlay.mkdir()
        (overlay / "package.json").write_bytes(updated.encode("utf-8"))
        new_asar, new_exe = workspace / "new.asar", workspace / "new.exe"
        subprocess.run(["node", str(ROOT / "maintenance/rebuild-asar-overlay.mjs"),
                        str(asar), str(exe), str(overlay), str(new_asar), str(new_exe), args.version], check=True)
        new_asar.replace(asar)
        new_exe.replace(exe)
        payload.rename(final)
    print(final)


if __name__ == "__main__":
    main()

