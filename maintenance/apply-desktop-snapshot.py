"""Apply Carb's maintained app snapshot to an extracted Windows payload before packaging."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app"
MANIFEST = APP / "snapshot-manifest.json"
# Retire only these known application files. Never scan profile or project data.
RETIRED = (
    "Configure-CarbPoints.ps1",
    "resources/web/assets/carb-points.mjs",
    "resources/web/assets/carb-points-config.mjs",
    "resources/web/assets/carb-points.css",
)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def asar_header(path):
    with path.open("rb") as source:
        prefix = source.read(16)
        size, header_size, _, json_size = struct.unpack("<IIII", prefix)
        if size != 4 or json_size > header_size - 8:
            raise ValueError("Invalid Electron archive")
        data = source.read(json_size)
    return json.loads(data)["files"], digest(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("payload", type=Path, help="An extracted release in the project's .build directory")
    parser.add_argument("--record", action="store_true", help="Record verified snapshot members for this release")
    parser.add_argument("--icon", type=Path, help="Optional Windows executable icon")
    args = parser.parse_args()
    payload = args.payload.resolve(strict=True)
    version = json.loads((APP / "asar/package.json").read_bytes())["version"]
    build = ROOT / ".build"
    if not payload.is_relative_to(build) or payload.name != f"Carb-{version}":
        parser.error("Select an isolated .build/.../Carb-<version> directory")
    archive = payload / "resources/app.asar"
    exe = payload / "Carb.exe"
    header, _ = asar_header(archive)
    manifest = json.loads(MANIFEST.read_bytes())
    old = {item["path"]: item for item in manifest["files"]}
    inputs = sorted(file for area in ("asar", "resources") for file in (APP / area).rglob("*") if file.is_file())
    input_names = {file.relative_to(APP).as_posix() for file in inputs}
    if input_names.intersection(RETIRED):
        raise ValueError("Removed checkout assets must not be staged")
    missing = old.keys() - input_names - set(RETIRED)
    if missing:
        raise ValueError(f"Missing snapshot files: {sorted(missing)[:8]}")
    with tempfile.TemporaryDirectory(prefix="desktop-overlay-", dir=build) as work:
        stage = Path(work)
        overlay = stage / "asar"
        overlay.mkdir()

        def apply_member(file):
            name = file.relative_to(APP).as_posix()
            default_source = "resources/app.asar::" + name[5:] if name.startswith("asar/") else name
            source = old.get(name, {}).get("source", default_source)
            data = file.read_bytes()
            checksum = digest(data)
            if "::" in source:
                member = Path(source.split("::", 1)[1])
                node = {"files": header}
                for part in member.parts:
                    node = node.get("files", {}).get(part, {})
                changed = node.get("integrity", {}).get("hash") != checksum
                target = overlay / member
            else:
                target = payload / source
                if not target.resolve().is_relative_to(payload):
                    raise ValueError(source)
                changed = not target.is_file() or digest(target.read_bytes()) != checksum
            if changed:
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(data)
            return {"path": name, "bytes": len(data), "sha256": checksum, "source": source}, changed

        with ThreadPoolExecutor(max_workers=8) as pool:
            results = list(pool.map(apply_member, inputs))
        if any(overlay.rglob("*")) or args.icon:
            # An icon-only rebuild still requires a member in the source overlay.
            shutil.copyfile(APP / "asar/package.json", overlay / "package.json")
            cmd = ["node", ROOT / "maintenance/rebuild-asar-overlay.mjs", archive, exe, overlay,
                   stage / "app.asar", stage / "Carb.exe", version]
            if args.icon:
                opts = stage / "branding.json"
                opts.write_text(json.dumps({"branding": {"iconPath": str(args.icon.resolve(strict=True))}}))
                cmd.append(opts)
            subprocess.run(cmd, check=True)
            (stage / "app.asar").replace(archive)
            (stage / "Carb.exe").replace(exe)
    for relative in RETIRED:
        target = payload / relative
        if not target.resolve().is_relative_to(payload):
            raise ValueError(relative)
        target.unlink(missing_ok=True)
    fresh = {record["path"]: record for record, _ in results}
    records = [fresh[name] for name in old if name in fresh] + [fresh[name] for name in sorted(fresh.keys() - old.keys())]
    if args.record:
        _, header_digest = asar_header(archive)
        with archive.open("rb") as file:
            manifest["sourceAsar"].update(sha256=hashlib.file_digest(file, "sha256").hexdigest(), headerSha256=header_digest)
        manifest.update(version=version, sourceRelease=f"Carb-{version}", files=records, fileCount=len(records),
                        totalBytes=sum(record["bytes"] for record in records))
        areas = {"/".join(record["path"].split("/")[:2]) + "/" for record in records if record["path"].startswith("resources/") and record["path"].count("/") >= 2}
        current = manifest["scope"]["resources"]
        current.extend(sorted(areas - set(current)))
        MANIFEST.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
    print(f"Applied {sum(changed for _, changed in results)} changed files from {len(records)} snapshot members")


if __name__ == "__main__":
    main()
