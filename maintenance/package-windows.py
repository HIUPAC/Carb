"""Build and independently verify the Carb Windows installer and portable ZIP (Python 3.11+)."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import struct
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile


ROOT = Path(__file__).resolve().parents[1]
APP_ID = "{{65CB7ABA-432C-4AC1-BA3E-93F8CA097145}"
DEFAULT_DIR = r"{localappdata}\Programs\Carb"


def check(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def pe_certificate(path):
    with path.open("rb") as stream:
        header = stream.read(64)
        if len(header) != 64 or header[:2] != b"MZ":
            return None
        stream.seek(struct.unpack_from("<I", header, 60)[0])
        coff = stream.read(24)
        if len(coff) != 24 or coff[:4] != b"PE\0\0":
            return None
        optional = stream.read(struct.unpack_from("<H", coff, 20)[0])
        offset, size = struct.unpack_from("<II", optional, {0x10B: 128, 0x20B: 144}[struct.unpack_from("<H", optional)[0]])
        check(bool(offset) == bool(size) and offset + size <= path.stat().st_size, f"Invalid PE certificate table: {path}")
        return bool(size)


def inventory(directory):
    def record(path):
        name = path.relative_to(directory).as_posix()
        return {"path": name, "bytes": path.stat().st_size, "sha256": digest(path)}

    files = sorted((path for path in directory.rglob("*") if path.is_file()), key=lambda p: p.relative_to(directory).as_posix())
    with ThreadPoolExecutor(max_workers=8) as pool:
        records = list(pool.map(record, files))
    return records


def run_logged(command, log):
    with log.open("wb") as stream:
        result = subprocess.run(command, stdout=stream, stderr=subprocess.STDOUT)
    if result.returncode:
        tail = log.read_bytes()[-1800:].decode("utf-8", errors="replace")
        raise RuntimeError(f"{command[0]} failed ({result.returncode})\n{tail}")


def portable(payload, target, records):
    with ZipFile(target, "x", compression=ZIP_DEFLATED, compresslevel=6) as archive:
        for item in records:
            archive.write(payload / item["path"], f"{payload.name}/{item['path']}")
    with ZipFile(target) as archive:
        check(len(archive.infolist()) == len(records), "ZIP member count mismatch")
        for member, item in zip(archive.infolist(), records, strict=True):
            check(member.filename == f"{payload.name}/{item['path']}" and member.file_size == item["bytes"],
                  f"Unexpected ZIP member {member.filename}")
            with archive.open(member) as stream:
                check(hashlib.file_digest(stream, "sha256").hexdigest() == item["sha256"], member.filename)


def pe_metadata(path):
    env = {**os.environ, "CARB_INSPECT_PE": str(path)}
    script = """
    [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
    $v = (Get-Item -LiteralPath $env:CARB_INSPECT_PE).VersionInfo
    $s = Get-AuthenticodeSignature -LiteralPath $env:CARB_INSPECT_PE
    [pscustomobject]@{company=$v.CompanyName.Trim(); product=$v.ProductName.Trim(); version=$v.ProductVersion.Trim();
      description=$v.FileDescription.Trim(); status=$s.Status.ToString(); signer=$s.SignerCertificate.Subject} | ConvertTo-Json
    """
    shell = shutil.which("pwsh.exe") or "powershell.exe"
    return json.loads(subprocess.check_output([shell, "-NoProfile", "-Command", script], env=env).decode("utf-8-sig"))


def app_path(directory, relative):
    member = PurePosixPath(relative)
    check(not member.is_absolute() and "\\" not in relative and ":" not in relative and ".." not in member.parts, relative)
    result = directory.joinpath(*member.parts).resolve()
    check(result.is_relative_to(directory.resolve()) and result != directory.resolve(), relative)
    return result


def simulate_upgrade(previous, records, setup_text, fresh, work, previous_checksum=None):
    previous_dir = work / "upgrade" / "Programs" / "Carb"
    previous_dir.mkdir(parents=True)
    profile = work / "upgrade" / "AppData" / "CarbData"
    profile.mkdir(parents=True)
    sentinel = profile / "existing-settings.json"
    sentinel.write_bytes(b'{"user":"upgrade-check"}')
    previous_version = previous.name.removeprefix("Carb-").removesuffix("-win-x64-portable.zip")
    reference = previous_checksum or ROOT / "release" / (previous.name + ".sha256")
    check(digest(previous) == reference.read_text(encoding="utf-8-sig").split()[0], "Previous ZIP differs from its release hash")
    prefix = f"Carb-{previous_version}/"
    with ZipFile(previous) as archive:
        for member in archive.infolist():
            if member.is_dir():
                continue
            check(member.filename.startswith(prefix), member.filename)
            name = member.filename.removeprefix(prefix)
            target = app_path(previous_dir, name)
            target.parent.mkdir(parents=True, exist_ok=True)
            with archive.open(member) as src, target.open("xb") as dest:
                shutil.copyfileobj(src, dest)
    # Apply only the file replacements/deletions documented by the actual installer.
    section = setup_text.partition("[InstallDelete]")[2].split("\n[", 1)[0]
    for line in section.splitlines():
        if not line.strip():
            continue
        rule = re.fullmatch(r'Type: files; Name: "\{app\}\\([^"]+)";\s*', line)
        check(rule is not None, f"Unsupported upgrade deletion rule: {line}")
        app_path(previous_dir, rule[1].replace("\\", "/")).unlink(missing_ok=True)
    shutil.copytree(fresh, previous_dir, dirs_exist_ok=True)
    check(records == inventory(previous_dir), "Upgrade left missing, stale or modified files")
    check(sentinel.read_bytes() == b'{"user":"upgrade-check"}', "Existing user data changed")


def verify_installer(installer, unpacker, previous, work, records, version, previous_checksum=None):
    extracted = work / "extracted"
    extracted.mkdir()
    run_logged([unpacker, "-x", "-b", "-q", "-o", "-u", "-m", "-d" + str(extracted),
                installer, "{app}\\*", "install_script.iss"], work / "extract.log")
    setup = (extracted / "install_script.iss").read_text(encoding="utf-8-sig")
    for line in (f"AppId={APP_ID}", f"AppVersion={version}", "AppName=Carb", f"DefaultDirName={DEFAULT_DIR}",
                 "PrivilegesRequired=lowest", "ArchitecturesInstallIn64BitMode=x64compatible"):
        check(line in setup.splitlines(), f"Incorrect installer metadata: {line}")
    fresh = extracted / "{app}"
    check(inventory(fresh) == records, "Extracted installer payload differs from portable payload")
    simulate_upgrade(previous, records, setup, fresh, work, previous_checksum)
    info = pe_metadata(installer)
    check(info["version"] in (version, version + ".0") and info["company"] == "冰轮" and info["product"] == "Carb"
          and info["description"] == "Carb Installer", "Incorrect installer PE branding or version")
    return info


def build(opts):
    version = opts.version
    check(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version), "Expected a version like 5.6.15")
    payload = (opts.payload or ROOT / ".build" / f"Carb-{version}").resolve()
    final = (opts.output or ROOT / "dist" / f"v{version}").resolve()
    check(payload.name == f"Carb-{version}", "Unexpected portable archive root")
    final.parent.mkdir(parents=True, exist_ok=True)
    check(not final.exists() or not any(final.iterdir()), f"Output already exists: {final}")
    for name in ["Carb.exe", "resources/app.asar", "resources/web/index.html", "resources/LICENSE", "resources/NOTICE"]:
        check((payload / name).is_file(), f"Missing payload file: {name}")
    records = inventory(payload)
    for item in records:
        name = item["path"]
        check(not re.search(r"(^|/)(?:configure-carbpoints\.ps1|carb-points[.-].*)$", name, re.I),
              f"Retired payment file: {name}")
        if PurePosixPath(name).name.lower() != ".env.example":
            check(not re.search(r"(^|/)(\.env($|\.)|\.git/)|\.(env|key|pem|pfx|p12|sqlite3?)$", name, re.I),
                  f"Unexpected credential, environment or database file: {name}")
    executable = pe_metadata(payload / "Carb.exe")
    check(executable["version"] in (version, version + ".0") and executable["product"] == "Carb", "Incorrect Carb.exe version")
    pe_files = [pe_certificate(payload / f["path"]) for f in records]
    with tempfile.TemporaryDirectory(prefix=f"verify-windows-{version}-", dir=ROOT / ".build") as tmp:
        work = Path(tmp)
        stage = work / "release"
        stage.mkdir()
        installer = stage / f"Carb-Setup-{version}-win-x64.exe"
        portable_zip = stage / f"Carb-{version}-win-x64-portable.zip"
        script = ROOT / "carb-work/installer/Carb.iss"
        compiler_args = [opts.iscc, f"/DAppVersion={version}", f"/DPayloadDir={payload}",
                         f"/DOutputDir={stage}", f"/DIconFile={ROOT / 'carb-work/payload-metadata/carb.ico'}", script]
        print(f"Packaging {len(records)} files from {payload}", flush=True)
        with ThreadPoolExecutor(max_workers=2) as pool:
            zipped = pool.submit(portable, payload, portable_zip, records)
            run_logged(compiler_args, work / "iscc.log")
            zipped.result()
        print("Compiled installer and verified ZIP. Checking extracted payload and upgrade.", flush=True)
        info = verify_installer(installer, opts.innounp, opts.previous_zip, work, records, version, opts.previous_checksum)
        signed = sum(value is True for value in pe_files)
        hashes = {asset.name: digest(asset) for asset in (installer, portable_zip)}
        report = dict(schemaVersion=1, productName="Carb", publisherDisplayName="冰轮", version=version,
                      architecture="win-x64", installerLanguages=["简体中文（默认）", "English", "日本語"],
                      builtAtUtc=datetime.now(timezone.utc).isoformat(timespec="seconds"),
                      installer=installer.name, bytes=installer.stat().st_size, sha256=hashes[installer.name],
                      signatureStatus=info["status"], signerSubject=info["signer"], signedUninstaller=False,
                      payloadSigningScope="PE embedded certificate table presence" if signed else "All PE embedded certificate tables absent",
                      payloadPeFileCount=sum(value is not None for value in pe_files), payloadEmbeddedSignatureCount=signed,
                      installerEmbeddedSignatureCount=int(bool(pe_certificate(installer))),
                      defaultInstallDirectory=r"%LocalAppData%\Programs\Carb", executable="Carb.exe",
                      payloadFileCount=len(records), payloadBytes=sum(f["bytes"] for f in records), files=records)
        installer.with_suffix(".manifest.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        for name, checksum in hashes.items():
            (stage / (name + ".sha256")).write_text(f"{checksum}  {name}\n", encoding="ascii")
        if final.exists():
            final.rmdir()  # Empty output directory only.
        stage.rename(final)
        print(json.dumps({"directory": str(final), "hashes": hashes, "files": len(records), "signature": info["status"]}))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version")
    parser.add_argument("--iscc", required=True, type=Path, help="Inno Setup command-line compiler")
    parser.add_argument("--innounp", required=True, type=Path, help="innounp with support for the installed Inno version")
    parser.add_argument("--previous-zip", required=True, type=Path, help="Previous official portable ZIP for upgrade verification")
    parser.add_argument("--previous-checksum", type=Path, help="Sidecar for the exact baseline when rebuilding the same version")
    parser.add_argument("--payload", type=Path, help="Prepared Carb-<version> directory")
    parser.add_argument("--output", type=Path, help="Empty directory for verified release files")
    build(parser.parse_args())
