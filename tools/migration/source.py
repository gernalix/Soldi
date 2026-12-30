"""Read a sealed, complete snapshot. Only selected profile members reach private staging."""
from __future__ import annotations

import hashlib
import re
import shutil
import stat
import struct
import subprocess
import uuid
import zipfile
from contextlib import contextmanager, closing
from pathlib import Path

from contract import (AUXILIARY, CHUNK, FORMAT, LAYOUT, MAX_BYTES, Blocked, array, count, digest_file,
                      integrity, local, need, obj, parse, quote, read_only, sha, string, wire)


def fingerprint(path: Path):
    need(not path.is_symlink(), "Source may not be a symbolic link")
    if path.is_file():
        return digest_file(path)
    need(path.is_dir(), "No source")
    inventory = []
    for item in sorted(path.rglob("*")):
        need(not item.is_symlink() and (item.is_file() or item.is_dir()), "Unsafe member")
        if item.is_file():
            inventory.append((item.relative_to(path).as_posix(), item.stat().st_size, digest_file(item)))
    return sha(wire(inventory).encode())


def decrypt(encrypted, plain, identity):
    need(identity and identity.is_file(), "Local age identity required")
    with plain.open("xb") as output, encrypted.open("rb") as source:
        status = subprocess.run(["age", "-d", "-i", str(identity.resolve())], stdin=source, stdout=output,
                                stderr=subprocess.DEVNULL, check=False)
    need(status.returncode == 0, "Cannot decrypt or authenticate input")


def check_wal(path):
    """Check all sealed SQLite frames, including byte order, salt, length and final commit.
    This is SQLite's ordinary journal checksum. SQLite itself replays the file in mode=ro.
    A live, recycled or partially written journal is not a sealed copy.
    """
    if path.stat().st_size == 0:
        return
    with path.open("rb") as src:
        head = src.read(32)
        need(len(head) == 32, "Truncated WAL header")
        magic, version, page = struct.unpack(">III", head[:12])
        need(magic in (0x377F0682, 0x377F0683) and version == 3007000, "Unknown WAL version")
        need(512 <= page <= 65536 and page & (page - 1) == 0, "Bad WAL page size")
        words = "<II" if magic == 0x377F0682 else ">II"
        a = b = 0

        def update(data):
            nonlocal a, b
            for x, y in struct.iter_unpack(words, data):
                a = (a + x + b) & 0xFFFFFFFF
                b = (b + y + a) & 0xFFFFFFFF
            return struct.pack(">II", a, b)
        need(update(head[:24]) == head[24:], "WAL header checksum mismatch")
        committed = False
        while frame := src.read(24):
            block = src.read(page)
            need(len(frame) == 24 and len(block) == page and frame[8:16] == head[16:24], "Incomplete or recycled WAL")
            need(int.from_bytes(frame[:4]) != 0 and update(frame[:8] + block) == frame[16:], "WAL frame checksum mismatch")
            committed = int.from_bytes(frame[4:8]) > 0
        need(committed, "WAL does not end at a commit. Make a clean export")


class Snapshot:
    def __init__(self, path, work, source_key=None, synthetic=False):
        self.path = path
        self.work = work
        self.synthetic = synthetic
        self.start = fingerprint(path)
        self.files = {}
        self.zip = None
        self.plain = None
        if path.is_dir():
            self.names = {item.relative_to(path).as_posix() for item in path.rglob("*") if item.is_file()}
            need((path / "manifest.json").stat().st_size <= 1048576, "Manifest too large")
            self.manifest = obj(parse((path / "manifest.json").read_bytes()))
            self.read_members()
        else:
            if not zipfile.is_zipfile(path):
                self.plain = work / "authenticated.zip"
                decrypt(path, self.plain, source_key)
            with zipfile.ZipFile(self.plain or path) as archive:
                self.zip = archive
                infos = archive.infolist()
                self.names = {entry.filename for entry in infos}
                need(len(self.names) == len(infos) <= 10000 and
                     all(not entry.is_dir() and entry.filename == entry.orig_filename and not entry.flag_bits & 1
                         and not stat.S_ISLNK(entry.external_attr >> 16) for entry in infos), "Invalid or duplicate archive member")
                need(archive.getinfo("manifest.json").file_size <= 1048576, "Manifest too large")
                self.manifest = obj(parse(archive.read("manifest.json")))
                self.read_members()
            self.zip = None
        self.unchanged()

    def unchanged(self):
        need(fingerprint(self.path) == self.start, "Source changed. Freeze writes and create a fresh copy")

    def read_members(self):
        m = self.manifest
        token = string(m["format"], 100)
        synthetic = self.synthetic and token == "sample-database-bundle"
        need((synthetic or sha(token.encode()) == LAYOUT["envelopeSha256"]) and count(m["version"]) == 1,
             "Unsupported bundle identity or version")
        self.prefix = token.removesuffix("-database-bundle")
        need(re.fullmatch("[a-z]+", self.prefix), "Bad envelope")
        self.created = count(m["createdAtMs"])
        self.profiles = array(m["profiles"])
        self.active = m["activeProfileId"]
        ids = {p["id"] for p in self.profiles}
        need(1 <= len(ids) == len(self.profiles) <= int(FORMAT["maxProfiles"]) and self.active in ids, "Invalid profile inventory")
        expected = set()
        names = set()
        for profile in self.profiles:
            key, label = profile["id"], string(profile["name"], 80)
            need(key == "personal" or str(uuid.UUID(key)) == key, "Invalid profile key")
            need(label.strip() == label and label.casefold() not in names and len(label.encode("utf-16-le")) <= 160
                 and not re.search(r"[\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]", label), "Ambiguous profile name")
            names.add(label.casefold())
            count(profile["generation"])
            expected.add(f"profiles/{key}.db")
        archives = array(m["archives"])
        need(len(archives) == len({row["name"] for row in archives}), "Duplicate optional archive")
        for record in archives:
            need(re.fullmatch(r"[a-zA-Z0-9_-]+\.sqlite", record["name"]), "Unknown archive name")
            count(record["revision"])
            expected.add("archives/" + record["name"])
        references = set()
        for item in array(m.get("attachments", [])):
            ref = (item["profileId"], item["kind"], item["rowId"])
            need(ref not in references and ref[0] in ids and ref[1] in ("place_photo", "resource_document") and
                 string(ref[2]) and item["source"].startswith("content://") and
                 item["path"] == f"attachments/{ref[0]}/{sha(item['source'].encode())}.bin", "Unsupported reference inventory")
            references.add(ref)
            expected.add(item["path"])
        # Directory copies explicitly declare WAL presence for every profile, even when absent.
        if self.path.is_dir():
            sidecars = obj(m["wal"])
            need(set(sidecars) == ids and all(type(value) is bool for value in sidecars.values()), "WAL inventory required")
            expected |= {f"profiles/{key}.db-wal" for key in ids if sidecars[key]}
        members = array(m["members"])
        need(len(members) == len(expected) < 10000 and {r["path"] for r in members} == expected
             and self.names == expected | {"manifest.json"}, "Inventory mismatch or duplicated member")
        size = sum(count(r["bytes"]) for r in members)
        need(size <= MAX_BYTES, "Source exceeds supported size")
        need(shutil.disk_usage(self.work).free >= size * 6 + 16 * 1024**2, "Insufficient private space")
        for r in members:
            name = r["path"]
            stream = self.zip.open(name) if self.zip else (self.path / name).open("rb")
            with stream:
                if name.startswith("profiles/"):
                    target = self.work / Path(name).name
                    with target.open("xb") as sink:
                        self.verify_stream(stream, r, sink)
                    self.files[name] = target
                    if name.endswith("-wal"):
                        check_wal(target)
                else:
                    self.verify_stream(stream, r)

    @staticmethod
    def verify_stream(stream, meta, sink=None):
        digest, n = hashlib.sha256(), 0
        while data := stream.read(CHUNK):
            n += len(data)
            need(n <= meta["bytes"], "Uncompressed member larger than declaration")
            digest.update(data)
            if sink:
                sink.write(data)
        need(n == meta["bytes"] and digest.hexdigest() == meta["sha256"], "Member size or digest failed")

    @contextmanager
    def database(self, key):
        path = self.files[f"profiles/{key}.db"]
        with closing(read_only(path)) as db:
            db.execute("BEGIN")
            tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
            need(db.execute("PRAGMA user_version").fetchone()[0] == LAYOUT["version"]
                 and "room_master_table" in tables and
                 [r[0] for r in db.execute("SELECT identity_hash FROM room_master_table WHERE id=42")] == [LAYOUT["identity"]],
                 "Unsupported schema identity")
            if Path(str(path) + "-wal").exists():
                need(db.execute("PRAGMA journal_mode").fetchone()[0] == "wal", "WAL not paired with its database")
            financial = {name for name in tables if name.startswith("finance_")}
            need(financial == set(LAYOUT["tables"]), "Missing or unknown financial table")
            for table, fields in LAYOUT["tables"].items():
                actual = {r[1]: r[2].upper() for r in db.execute("PRAGMA table_xinfo(" + quote(table) + ")")}
                need(actual == fields, "Changed financial columns")
            for table, fields in AUXILIARY.items():
                need(table in tables and set(fields.split()) <=
                     {r[1] for r in db.execute("PRAGMA table_info(" + quote(table) + ")")}, "Required relationship projection missing")
            integrity(db)
            yield db

    @staticmethod
    def profile_id(key):
        return local("profile", key)
