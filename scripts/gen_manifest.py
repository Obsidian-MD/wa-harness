#!/usr/bin/env python3
"""Build the release manifest.json: version, commit, date, APK sha256 and the built-in mods with their .wamod files."""
import argparse
import datetime
import glob
import hashlib
import json
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def git(*args):
    try:
        out = subprocess.run(["git", "-C", ROOT, *args], capture_output=True, text=True)
        return out.stdout.strip() if out.returncode == 0 else None
    except OSError:
        return None


def asset(path):
    return {"name": os.path.basename(path), "size": os.path.getsize(path), "sha256": sha256(path)}


def mods(wamod_dir=None):
    out = []
    for path in sorted(glob.glob(os.path.join(ROOT, "mods", "*", "src", "main", "wamod", "manifest.json"))):
        m = json.load(open(path))
        entry = {"id": m["id"], "name": m.get("name", m["id"]), "version": m.get("version", "0")}
        wamod = os.path.join(wamod_dir, m["id"] + ".wamod") if wamod_dir else None
        if wamod and os.path.isfile(wamod):
            entry["file"] = asset(wamod)
        out.append(entry)
    return out


def build(apk, tag, changelog, wamod_dir=None):
    count = git("rev-list", "--count", "HEAD")
    manifest = {
        "version": tag.lstrip("v") if tag else (("0.%s.0" % count) if count else "0.0.0-dev"),
        "versionCode": int(count) if count else 1,
        "tag": tag,
        "commit": git("rev-parse", "HEAD"),
        "date": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "mods": mods(wamod_dir),
        "changelog": changelog or "",
    }
    if apk:
        manifest["apk"] = asset(apk)
    return manifest


def selftest():
    import tempfile
    with tempfile.NamedTemporaryFile(delete=False) as f:
        f.write(b"abc")
        p = f.name
    assert sha256(p) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    os.unlink(p)
    assert build(None, "v1.2.3", "x")["version"] == "1.2.3"
    d = tempfile.mkdtemp()
    first = mods()[0]["id"]
    open(os.path.join(d, first + ".wamod"), "wb").write(b"abc")
    m = mods(d)[0]
    assert m["file"]["name"] == first + ".wamod" and m["file"]["size"] == 3, m
    print("selftest ok")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk")
    ap.add_argument("--tag")
    ap.add_argument("--changelog", default="")
    ap.add_argument("--wamod-dir")
    ap.add_argument("--out", default="-")
    ap.add_argument("--selftest", action="store_true")
    args = ap.parse_args()
    if args.selftest:
        return selftest()
    text = json.dumps(build(args.apk, args.tag, args.changelog, args.wamod_dir), indent=2, ensure_ascii=False)
    if args.out == "-":
        print(text)
    else:
        open(args.out, "w").write(text + "\n")


if __name__ == "__main__":
    sys.exit(main())
