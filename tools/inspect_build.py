#!/usr/bin/env python3
"""
inspect_build.py — host-side twin of the on-device BuildInspector.

Run this on your PC against the Family Time build *before* moving 800 MB to the phone.
It answers: which executable do I launch, is it Mono or IL2CPP, which Unity version,
is there a DX11 and/or DX12 variant, and does the payload carry GPU-compute markers?

Usage:
    python3 tools/inspect_build.py "/path/to/Family Time"           # a folder
    python3 tools/inspect_build.py build.zip                        # a zip
    python3 tools/inspect_build.py build.zip --json report.json

Exit code is 0 for "recognised Unity player layout", 1 otherwise, so it can gate CI.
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

# Markers that mean "this build dispatches GPU compute". Presence => translation layers
# without compute support will lose foliage/water or die at map generation.
COMPUTE_TOKENS = (b"ComputeShader", b"B10G11R11", b"UnityComputeShader")

ASSET_EXT = (".assets", ".unity3d", ".bundle", ".ress", ".resource")
VERSION_SNIFF_BYTES = 8 * 1024 * 1024
TOKEN_SCAN_BYTES = 12 * 1024 * 1024


@dataclass
class Facts:
    source: str = "none"
    path: str = ""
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
    notes: list[str] = field(default_factory=list)

    @property
    def looks_like_unity(self) -> bool:
        return self.has_unity_player and self.data_dir is not None


def human(n: int) -> str:
    v = float(n)
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if v < 1024 or unit == "TB":
            return f"{v:.1f} {unit}" if unit != "B" else f"{int(v)} B"
        v /= 1024
    return f"{n} B"


def scan_tokens(fp, limit: int) -> str | None:
    read = 0
    carry = b""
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
    candidates: list[str] = []
    for dirpath, dirnames, filenames in os.walk(root):
        rel_dir = os.path.relpath(dirpath, root).replace(os.sep, "/")
        for d in dirnames:
            _accept(f, (rel_dir + "/" + d if rel_dir != "." else d) + "/", 0)
        for name in filenames:
            rel = rel_dir + "/" + name if rel_dir != "." else name
            full = os.path.join(dirpath, name)
            try:
                size = os.path.getsize(full)
            except OSError:
                size = 0
            f.file_count += 1
            f.total_bytes += size
            if _accept(f, rel, size) and name.lower().endswith(ASSET_EXT):
                candidates.append((full, size))

    # Unity version
    if f.data_dir:
        ggm = os.path.join(root, f.data_dir, "globalgamemanagers")
        if os.path.isfile(ggm):
            with open(ggm, "rb") as fp:
                blob = fp.read(VERSION_SNIFF_BYTES)
            m = UNITY_VERSION_RE.findall(blob.decode("latin-1"))
            if m:
                f.unity_version = m[-1]

    # Compute markers, biggest assets first but bounded
    candidates.sort(key=lambda t: -t[1])
    budget = TOKEN_SCAN_BYTES
    for full, size in candidates[:6]:
        if budget <= 0:
            break
        try:
            with open(full, "rb") as fp:
                hit = scan_tokens(fp, min(budget, TOKEN_SCAN_BYTES))
        except OSError:
            hit = None
        budget -= TOKEN_SCAN_BYTES
        if hit:
            f.compute_hint = True
            f.compute_evidence = f"{hit} found in {os.path.basename(full)}"
            break
    if f.has_il2cpp and f.has_mono:
        f.has_mono = False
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
            if f.unity_version is None and (low.endswith("globalgamemanagers")
                                            or low.endswith("boot.config")):
                with z.open(info) as fp:
                    blob = fp.read(VERSION_SNIFF_BYTES)
                m = UNITY_VERSION_RE.findall(blob.decode("latin-1"))
                if m:
                    f.unity_version = m[-1]
            if is_asset and not f.compute_hint and low.endswith(ASSET_EXT) \
                    and info.file_size <= 256 * 1024 * 1024:
                with z.open(info) as fp:
                    hit = scan_tokens(fp, TOKEN_SCAN_BYTES)
                if hit:
                    f.compute_hint = True
                    f.compute_evidence = f"{hit} found in {os.path.basename(name)}"
    _finish(f)
    return f


def _accept(f: Facts, path: str, size: int) -> bool:
    p = path.replace("\\", "/")
    low = p.lower()
    base = low.rsplit("/", 1)[-1]

    if low.endswith(".exe"):
        if base.startswith("unitycrashhandler"):
            return False
        if f.exe is None or "familytime" in base or "familitime" in base:
            f.exe = p.rsplit("/", 1)[-1]
    elif low.endswith("unityplayer.dll"):
        f.has_unity_player = True
    elif low.endswith("gameassembly.dll"):
        f.has_il2cpp = True
    elif "monobleedingedge/" in low or low.endswith("monobleedingedge"):
        f.has_mono = True
    elif low.startswith("dx11/") or "/dx11/" in low:
        f.has_dx11_dir = True
    elif low.startswith("dx12/") or "/dx12/" in low:
        f.has_dx12_dir = True

    m = re.search(r"(?i)/([^/]+)_data/", "/" + p)
    if m and f.data_dir is None:
        f.data_dir = m.group(1) + "_Data"

    return low.endswith(ASSET_EXT)


def _finish(f: Facts) -> None:
    if f.has_il2cpp:
        f.backend = "IL2CPP"
    elif f.has_mono:
        f.backend = "Mono"
    if f.has_dx11_dir and f.has_dx12_dir:
        f.notes.append("Both DX11 and DX12 builds present: use the DX11 one for DXVK.")
    elif f.has_dx12_dir and not f.has_dx11_dir:
        f.notes.append("DX12-only payload: the Android side then needs VKD3D-Proton.")
    if f.has_il2cpp:
        f.notes.append("IL2CPP: BepInEx 5 (Mono) plugins will not load.")


def api_summary(f: Facts) -> str:
    parts = [name for name, present in (("DX11", f.has_dx11_dir), ("DX12", f.has_dx12_dir)) if present]
    return " + ".join(parts) if parts else "single build (no DX split folders)"


def render(f: Facts) -> str:
    lines = [
        f"source        : {f.source} ({f.path})",
        f"executable    : {f.exe or '—'}",
        f"data folder   : {f.data_dir or '—'}",
        f"unity version : {f.unity_version or 'not detected'}",
        f"scripting     : {f.backend}",
        f"unityplayer   : {'yes' if f.has_unity_player else 'no'}"
        f"   mono: {'yes' if f.has_mono else 'no'}"
        f"   il2cpp: {'yes' if f.has_il2cpp else 'no'}",
        f"api builds    : {api_summary(f)}",
        f"payload       : {f.file_count} files, {human(f.total_bytes)}",
        f"compute hint  : {'YES — ' + str(f.compute_evidence) if f.compute_hint else 'no'}",
    ]
    lines += [f"note          : {n}" for n in f.notes]
    verdict = "RECOGNISED Unity player layout" if f.looks_like_unity else "NOT a Unity player layout"
    lines.append(f"verdict       : {verdict}")
    return "\n".join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description="Inspect a Family Time PC build.")
    ap.add_argument("target", help="game folder or .zip")
    ap.add_argument("--json", metavar="FILE", help="also write machine-readable JSON here")
    args = ap.parse_args()

    if not os.path.exists(args.target):
        print(f"error: no such path: {args.target}", file=sys.stderr)
        return 2

    facts = inspect_dir(args.target) if os.path.isdir(args.target) else inspect_zip(args.target)
    print(render(facts))
    if args.json:
        with open(args.json, "w", encoding="utf-8") as fp:
            json.dump(asdict(facts), fp, indent=2)
        print(f"\nwrote {args.json}")
    return 0 if facts.looks_like_unity else 1


if __name__ == "__main__":
    sys.exit(main())
