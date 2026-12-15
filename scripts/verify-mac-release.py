"""Check an actual single-architecture macOS release archive without extracting it."""
import argparse
from hashlib import sha1, sha256
import json
from pathlib import Path, PurePosixPath
import plistlib
import posixpath
import stat
import struct
from zipfile import ZipFile

CONTENTS = "Carb.app/Contents/"
CPUS = {"x64": 0x01000007, "arm64": 0x0100000C}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def members(files, prefix=""):
    for name, entry in files.items():
        require(name not in ("", ".", "..") and "/" not in name and "\\" not in name, name)
        if "files" in entry:
            yield from members(entry["files"], prefix + name + "/")
        else:
            yield prefix + name, entry


def check_asar(archive, plist, arch, version):
    root = CONTENTS + "Resources/app.asar"
    data = archive.read(root)
    _, header_size, _, json_size = struct.unpack_from("<4I", data)
    header = data[16:16 + json_size]
    expected = plist["ElectronAsarIntegrity"]["Resources/app.asar"]
    require(expected == {"algorithm": "SHA256", "hash": sha256(header).hexdigest()}, "ASAR header")
    entries = dict(members(json.loads(header)["files"]))
    unpacked = set()
    for name, record in entries.items():
        if record.get("unpacked"):
            unpacked.add(name)
            raw = archive.read(root + ".unpacked/" + name)
        else:
            start = 8 + header_size + int(record["offset"])
            raw = data[start:start + record["size"]]
        digest = record["integrity"]
        require(len(raw) == record["size"] and digest["algorithm"] == "SHA256", name)
        require(sha256(raw).hexdigest() == digest["hash"], name)
        if name == "package.json":
            require(json.loads(raw)["version"] == version, name)
    for path in ("node_modules/node-pty/prebuilds/darwin-" + arch + "/pty.node",
                 "node_modules/node-pty/prebuilds/darwin-" + arch + "/spawn-helper",
                 f"node_modules/@napi-rs/keyring-darwin-{arch}/keyring.darwin-{arch}.node"):
        require(path in unpacked, path)
    prefix = root + ".unpacked/"
    actual = {n[len(prefix):] for n in archive.namelist() if n.startswith(prefix) and not n.endswith("/")}
    require(unpacked == actual, f"ASAR unpacked files differ: {sorted(unpacked ^ actual)[:3]}")
    return len(entries)


def code_directory(data, name):
    offset = 32
    for _ in range(struct.unpack_from("<I", data, 16)[0]):
        command, size = struct.unpack_from("<II", data, offset)
        if command == 0x1D:
            start, length = struct.unpack_from("<II", data, offset + 8)
            signature = data[start:start + length]
            magic, _, count = struct.unpack_from(">III", signature)
            require(magic == 0xFADE0CC0, name)
            strong_directory = None
            for index in range(count):
                kind, begin = struct.unpack_from(">II", signature, 12 + 8 * index)
                if kind != 0 and not 0x1000 <= kind < 0x1005:
                    continue
                magic, length, _, _, hashes, _, _, pages, limit = struct.unpack_from(">9I", signature, begin)
                directory = signature[begin:begin + length]
                # Some x64 libraries include a legacy directory as well as SHA-256.
                width, algorithm = directory[36:38]
                require(magic == 0xFADE0C02 and (width, algorithm) in ((20, 1), (32, 2)), name)
                digest = sha256 if algorithm == 2 else sha1
                stride = 1 << directory[39]
                require(limit <= start and pages == (limit + stride - 1) // stride, name)
                for i in range(pages):
                    page = data[i * stride:min((i + 1) * stride, limit)]
                    require(digest(page).digest() == directory[hashes + i * width:hashes + (i + 1) * width],
                            f"Bad code page {i} in {name}")
                if algorithm == 2:
                    strong_directory = directory
            require(strong_directory is not None, f"Missing SHA-256 signature {name}")
            return strong_directory
        offset += size
    raise ValueError(f"Missing Mach-O signature: {name}")


def executable(bundle):
    base = posixpath.basename(bundle)
    if base.endswith(".framework"):
        return bundle + "/Versions/A/" + base[:-10]
    if base.endswith(".app"):
        return bundle + "/Contents/MacOS/" + base[:-4]
    return bundle


def check_seals(archive, codes, digests):
    checked = 0
    for path in digests:
        if not path.endswith("/_CodeSignature/CodeResources"):
            continue
        prefix = path.split("_CodeSignature/")[0]
        seal = plistlib.loads(archive.read(path))
        for member, record in seal.get("files2", {}).items():
            name = prefix + member
            if "cdhash" in record:
                code = codes[executable(name)]
                require(sha256(code).digest()[:20] == record["cdhash"], f"Nested code {name}")
            else:
                require(record["hash2"] == digests[name], f"Resource seal {name}")
            checked += 1
        if prefix.endswith("/Contents/"):
            bundle = prefix[:-10]
            info = prefix + "Info.plist"
        else:
            bundle = prefix.split("/Versions/")[0]
            info = prefix + "Resources/Info.plist"
        code = codes[executable(bundle)]
        hashes, _, slots = struct.unpack_from(">III", code, 16)
        require(slots >= 3, f"Incomplete seal {bundle}")
        for slot, resource in ((1, info), (3, path)):
            start = hashes - slot * 32
            require(code[start:start + 32] == digests[resource], f"Signature mismatch {resource}")
    require(checked > 0, "No resource seals found")
    return checked


def verify(file, arch, version):
    with ZipFile(file) as archive:
        names = set(archive.namelist())
        require(len(names) == len(archive.infolist()), "Duplicate archive entries")
        links, codes, digests = {}, {}, {}
        for entry in archive.infolist():
            name = entry.filename
            require(name.startswith(CONTENTS) and "\\" not in name and ".." not in PurePosixPath(name).parts, name)
            require("carb-points" not in name.lower() and "configure-carbpoints" not in name.lower(), name)
            mode = entry.external_attr >> 16
            data = archive.read(entry)
            if stat.S_ISLNK(mode):
                target = posixpath.normpath(posixpath.join(posixpath.dirname(name), data.decode()))
                require(target.startswith(CONTENTS), f"Link outside app: {name}")
                links[name] = target
                continue
            require(data[:2] != b"MZ", f"Windows executable {name}")
            digests[name] = sha256(data).digest()
            if data.startswith(b"\xcf\xfa\xed\xfe"):
                require(struct.unpack_from("<I", data, 4)[0] == CPUS[arch] and mode & 0o111, name)
                codes[name] = code_directory(data, name)
            elif name.endswith("uninstall-carb.sh"):
                require(mode & 0o111 and b"\r\n" not in data, name)
        for source, target in links.items():
            for _ in range(len(links) + 1):
                parent = next((key for key in links if target == key or target.startswith(key + "/")), None)
                if not parent:
                    break
                target = links[parent] + target[len(parent):]
            require(target in digests or any(p.startswith(target + "/") for p in digests), f"Broken link {source}")
        info = plistlib.loads(archive.read(CONTENTS + "Info.plist"))
        require(info["CFBundleExecutable"] == "Carb" and info["CFBundleIdentifier"] == "com.icewheel.carb", "Bundle ID")
        require(info["CFBundleShortVersionString"] == info["CFBundleVersion"] == version, "Bundle version")
        require(CONTENTS + "MacOS/Carb" in codes and len(links) > 0, "Launcher and framework links")
        count = check_asar(archive, info, arch, version)
        seals = check_seals(archive, codes, digests)
        print(json.dumps(dict(file=file.name, version=version, minimum=info.get("LSMinimumSystemVersion"),
                              arch=arch, code=len(codes), links=len(links), asar=count, seals=seals)))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    current = json.loads((Path(__file__).resolve().parents[1] / "package.json").read_bytes())["version"]
    for cpu in CPUS:
        verify(args.directory / f"Carb-{current}-mac-{cpu}.zip", cpu, current)
