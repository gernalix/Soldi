#!/usr/bin/env python3
"""Write a reproducible product source archive from two committed, pinned Git trees."""
import argparse
import gzip
import io
import re
import subprocess
import tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PIN = "shared/android-common"
APP_PATHS = ["settings.gradle.kts", "gradlew", "gradlew.bat", "gradle.properties",
             "apps/soldi", "docs/product.md", "docs/privacy.md", "NOTICE.md"]
LIBRARY_PATHS = ["app-template", "backup", "build.gradle.kts", "gradle", "gradle.properties",
                 "gradlew", "gradlew.bat", "personal", "settings-ui", "storage", "third_party", "docs"]


def git(root, *args):
    return subprocess.check_output(["git","-C",str(root),*args])


def collect(root, rev, files, prefix=""):
    data = git(root, "archive", "--format=tar", rev, "--", *files)
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:") as archive:
        for record in archive:
            if record.isdir():
                continue
            path = Path(record.name)
            if path.is_absolute() or ".." in path.parts or set(path.parts) & {".git", "qa", "tools", "migration"}:
                raise ValueError("Invalid source entry")
            if record.issym():
                if record.name not in ("gradlew","gradle.properties") or record.linkname != PIN + "/" + record.name:
                    raise ValueError("Unsupported source link")
                yield prefix+record.name, record.mode, record.linkname
            elif record.isfile():
                yield prefix+record.name, record.mode, archive.extractfile(record).read()
            else:
                raise ValueError("Unexpected Git tree object")
    yield prefix+"source-revision.txt", 0o644, (rev+"\n").encode()


def export(out):
    app = git(ROOT,"rev-parse","HEAD").decode().strip()
    lib = git(ROOT,"rev-parse",app+":"+PIN).decode().strip()
    if not re.fullmatch("[a-f0-9]{40}",lib) or git(ROOT/PIN,"rev-parse","HEAD").decode().strip()!=lib:
        raise ValueError("Initialize the committed submodule")
    records = list(collect(ROOT,app,APP_PATHS))+list(collect(ROOT/PIN,lib,LIBRARY_PATHS,PIN+"/"))
    with out.open("xb") as file, gzip.GzipFile(filename="", mode="wb", fileobj=file, mtime=0) as compressed:
        with tarfile.open(mode="w|",fileobj=compressed,format=tarfile.PAX_FORMAT) as archive:
            for name,mode,value in sorted(records):
                record=tarfile.TarInfo(name)
                record.mode=0o755 if mode & 0o111 else 0o644
                if isinstance(value,str):
                    record.type=tarfile.SYMTYPE
                    record.linkname=value
                    archive.addfile(record)
                else:
                    record.size=len(value)
                    archive.addfile(record,io.BytesIO(value))


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive",type=Path)
    export(parser.parse_args().archive)
