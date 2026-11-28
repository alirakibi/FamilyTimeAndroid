#!/usr/bin/env python3
"""
inspect_build.py — host-side twin of the on-device BuildInspector.

Point it at any Windows game folder or archive. It reports the entry point the launcher would
pick, whether that entry point pairs with a "<Exe>_Data" folder (Unity player layout), which
Unity version is embedded, which D3D builds are present, and whether the payload carries
GPU-compute markers.

It is game-agnostic: no executable name is assumed. The heuristic is

    1. an .exe that has a sibling "<name>_Data/" directory  → Unity player layout
    2. otherwise the largest .exe that is not an installer/redistributable/crash handler

Usage:
    python3 tools/inspect_build.py "/path/to/Game Folder"      # a folder
    python3 tools/inspect_build.py game.zip                    # a zip
    python3 tools/inspect_build.py game.zip --json facts.json

Exit code 0 when a launchable executable was found, 1 otherwise, so it can gate CI.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import zipfile
from dataclasses import dataclass, field, asdict

UNITY_VERSION_RE = re.compile(r"(\d{4,5}\.\d+\.\d+[abfp]\d+)")

# Markers that mean "this build dispatches GPU compute". Presence => translation layers without
# compute support will lose geometry or fail at load.
COMPUTE_TOKENS = (b"ComputeShader", b"B10G11R11", b"UnityComputeShader")

# Never the game itself.
EXE_DENY = (
    "unins", "uninst", "setup", "install", "vcredist", "vc_redist", "dxsetup", "dxwebsetup",
    "crashhandler", "unitycrashhandler", "eossdk", "launcher_installer", "updater",
    "reporthelper", "createdump",
)

ASSET_EXT = (".assets", ".unity3d", ".bundle", ".ress", ".resource")
VERSION_SNIFF_BYTES = 8 * 1024 * 1024
TOKEN_SCAN_BYTES = 12 * 1024 * 1024


@dataclass
class Facts:
    source: str = "none"
    path: str = ""
    exe_rel: str | None = None
    exe: str | None = None
    data_dir: str | None = None
    unity_version: str | None = None
    backend: str = "unknown"
    has_unity_player: bool = False
    has_mono: bool = False
    has_il2cpp: bool = False
    has_dx11_dir: bool = False
    has_dx12_dir: bool = False
    compute_hint: bool = False
    compute_evidence: str | None = None
    file_count: int = 0
    total_bytes: int = 0
    exe_count: int = 0
    notes: list[str] = field(default_factory=list)
    _exes: dict = field(default_factory=dict, repr=False)
    _dirs: set = field(default_factory=set, repr=False)

    @property
    def looks_like_unity(self) -> bool:
        return self.has_unity_player and self.data_dir is not None


def human(n: int) -> str:
    v = float(n)
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if v < 1024 or unit == "TB":
            return f"{int(v)} B" if unit == "B" else f"{v:.1f} {unit}"
        v /= 1024
    return f"{n} B"


def denied(name: str) -> bool:
    low = name.lower()
    return any(bad in low for bad in EXE_DENY)


def choose_executable(f: Facts) -> None:
    best, best_score = None, None
    for rel, size in f._exes.items():
        name = rel.rsplit("/", 1)[-1]
        if denied(name):
            continue
        base = name.rsplit(".", 1)[0].lower()
        parent = rel.rsplit("/", 1)[0] + "/" if "/" in rel else ""
        unity_pair = f"{parent}{base.lower()}_data/" in f._dirs
        score = (1_000_000_000_000 if unity_pair else 0) + size
        if best_score is None or score > best_score:
            best, best_score = rel, score
    if best is None:
        return
    f.exe_rel = best
    f.exe = best.rsplit("/", 1)[-1]
    base = f.exe.rsplit(".", 1)[0]
    parent = best.rsplit("/", 1)[0] + "/" if "/" in best else ""
    if f"{parent}{base.lower()}_data/" in f._dirs:
        f.data_dir = f"{base}_Data"
    f.exe_count = sum(1 for r in f._exes if not denied(r.rsplit("/", 1)[-1]))


def scan_tokens(fp, limit: int) -> str | None:
    read, carry = 0, b""
    while read < limit:
        chunk = fp.read(1 << 16)
        if not chunk:
            break
        read += len(chunk)
        hay = carry + chunk
        for tok in COMPUTE_TOKENS:
            if tok in hay:
                return tok.decode("ascii")
        carry = hay[-32:]
    return None


def inspect_dir(root: str) -> Facts:
    f = Facts(source="directory", path=root)
    candidates: list[tuple[str, int]] = []
    for dirpath, dirnames, filenames in os.walk(root):
        rel_dir = os.path.relpath(dirpath, root).replace(os.sep, "/")
        prefix = "" if rel_dir == "." else rel_dir + "/"
        for d in dirnames:
            _accept(f, prefix + d + "/", 0)
        for name in filenames:
            rel = prefix + name
            try:
                size = os.path.getsize(os.path.join(dirpath, name))
            except OSError:
                size = 0
            f.file_count += 1
            f.total_bytes += size
            if _accept(f, rel, size) and name.lower().endswith(ASSET_EXT):
                candidates.append((os.path.join(dirpath, name), size))

    choose_executable(f)

    if f.data_dir and f.exe_rel:
        ggm = os.path.join(root, f.exe_rel.rsplit("/", 1)[0] if "/" in f.exe_rel else "",
                           f.data_dir, "globalgamemanagers")
        if os.path.isfile(ggm):
            with open(ggm, "rb") as fp:
                versions = UNITY_VERSION_RE.findall(fp.read(VERSION_SNIFF_BYTES).decode("latin-1"))
            if versions:
                f.unity_version = versions[-1]

    candidates.sort(key=lambda t: -t[1])
    budget = TOKEN_SCAN_BYTES
    for full, _size in candidates[:6]:
        if budget <= 0:
            break
        try:
            with open(full, "rb") as fp:
                hit = scan_tokens(fp, TOKEN_SCAN_BYTES)
        except OSError:
            hit = None
        budget -= TOKEN_SCAN_BYTES
        if hit:
            f.compute_hint = True
            f.compute_evidence = f"{hit} found in {os.path.basename(full)}"
            break

    _finish(f)
    return f


def inspect_zip(path: str) -> Facts:
    f = Facts(source="zip", path=path)
    with zipfile.ZipFile(path) as z:
        for info in z.infolist():
            name = info.filename.replace("\\", "/")
            if name.startswith("__MACOSX/"):
                continue
            if not info.is_dir():
                f.file_count += 1
                f.total_bytes += info.file_size
            is_asset = _accept(f, name, info.file_size)
            low = name.lower()
            if f.unity_version is None and not info.is_dir() and (
                    low.endswith("globalgamemanagers") or low.endswith("boot.config")):
                with z.open(info) as fp:
                    versions = UNITY_VERSION_RE.findall(
                        fp.read(VERSION_SNIFF_BYTES).decode("latin-1"))
                if versions:
                    f.unity_version = versions[-1]
            if is_asset and not f.compute_hint and low.endswith(ASSET_EXT) \
                    and info.file_size <= 256 * 1024 * 1024:
                with z.open(info) as fp:
                    hit = scan_tokens(fp, TOKEN_SCAN_BYTES)
                if hit:
                    f.compute_hint = True
                    f.compute_evidence = f"{hit} found in {os.path.basename(name)}"
    choose_executable(f)
    _finish(f)
    return f


def _accept(f: Facts, path: str, size: int) -> bool:
    p = path.replace("\\", "/")
    low = p.lower()

    if low.endswith("/"):
        f._dirs.add(low)
        if "monobleedingedge/" in low:
            f.has_mono = True
        if low.startswith("dx11/") or "/dx11/" in low:
            f.has_dx11_dir = True
        if low.startswith("dx12/") or "/dx12/" in low:
            f.has_dx12_dir = True
    elif low.endswith(".exe"):
        f._exes[p] = size
    elif low.endswith("unityplayer.dll"):
        f.has_unity_player = True
    elif low.endswith("gameassembly.dll"):
        f.has_il2cpp = True
    elif "monobleedingedge/" in low:
        f.has_mono = True

    return low.endswith(ASSET_EXT)


def _finish(f: Facts) -> None:
    if f.has_il2cpp:
        f.backend = "IL2CPP"
        f.has_mono = False
    elif f.has_mono:
        f.backend = "Mono"
    if f.has_dx11_dir and f.has_dx12_dir:
        f.notes.append("Both DX11 and DX12 builds present: the DX11 one is the realistic path.")
    elif f.has_dx12_dir and not f.has_dx11_dir:
        f.notes.append("DX12-only payload: the Android side then needs VKD3D-Proton.")
    if f.has_il2cpp:
        f.notes.append("IL2CPP: Mono-targeting mod loaders will not attach.")
    if f.has_unity_player and not f.data_dir:
        f.notes.append("UnityPlayer.dll present without the matching <Exe>_Data folder — the "
                       "executable cannot start on its own; import the whole folder.")


def api_summary(f: Facts) -> str:
    parts = [n for n, p in (("DX11", f.has_dx11_dir), ("DX12", f.has_dx12_dir)) if p]
    return " + ".join(parts) if parts else "single build (no DX split folders)"


def render(f: Facts) -> str:
    lines = [
        f"source        : {f.source} ({f.path})",
        f"executable    : {f.exe_rel or '—'}",
        f"data folder   : {f.data_dir or '—'}",
        f"engine        : {'Unity ' + (f.unity_version or '(version unknown)') if f.looks_like_unity else ('Unity player (incomplete)' if f.has_unity_player else 'non-Unity')}",
        f"scripting     : {f.backend}",
        f"unityplayer   : {'yes' if f.has_unity_player else 'no'}"
        f"   mono: {'yes' if f.has_mono else 'no'}"
        f"   il2cpp: {'yes' if f.has_il2cpp else 'no'}",
        f"api builds    : {api_summary(f)}",
        f"payload       : {f.file_count} files, {human(f.total_bytes)}",
        f"executables   : {len(f._exes)} found, {f.exe_count} plausible",
        f"compute hint  : {'YES — ' + str(f.compute_evidence) if f.compute_hint else 'no'}",
    ]
    lines += [f"note          : {n}" for n in f.notes]
    verdict = ("LAUNCHABLE " + f.exe) if f.exe_rel else "NO LAUNCHABLE EXECUTABLE"
    lines.append(f"verdict       : {verdict}")
    return "\n".join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description="Inspect any Windows game folder or archive.")
    ap.add_argument("target", help="game folder or .zip")
    ap.add_argument("--json", metavar="FILE", help="also write machine-readable JSON here")
    args = ap.parse_args()

    if not os.path.exists(args.target):
        print(f"error: no such path: {args.target}", file=sys.stderr)
        return 2

    facts = inspect_dir(args.target) if os.path.isdir(args.target) else inspect_zip(args.target)
    print(render(facts))
    if args.json:
        payload = {k: v for k, v in asdict(facts).items() if not k.startswith("_")}
        with open(args.json, "w", encoding="utf-8") as fp:
            json.dump(payload, fp, indent=2)
        print(f"\nwrote {args.json}")
    return 0 if facts.exe_rel else 1


if __name__ == "__main__":
    sys.exit(main())
