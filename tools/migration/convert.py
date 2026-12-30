#!/usr/bin/env python3
"""Offline, all-or-none import into a new Soldi backup for a pristine installation."""
from __future__ import annotations

import argparse
import json
import os
import shutil
import signal
import sqlite3
import subprocess
import sys
import tempfile
import time
import zipfile
from contextlib import closing
from pathlib import Path

from banking import project_preferences
from contract import (CHUNK, FORMAT, MAX_BYTES, PRODUCT, Blocked, count, digest_file, local, need, parse,
                      read_only, schema, wire)
from ledger import finance
from parity import Writer, read_back
from source import Snapshot, decrypt


def archive_path(key):
    return FORMAT["prefix"] + key + FORMAT["suffix"]


def seal(files, manifest, work, recipient):
    plain, sealed = work / "native.zip", work / "Soldi.bundle.age"
    body = wire(manifest).encode()
    need(len(body) <= int(FORMAT["maxManifestBytes"]), "Backup manifest too large")
    need(sum(path.stat().st_size for path in files.values()) + len(body) <= MAX_BYTES, "Native bundle too large")
    with zipfile.ZipFile(plain, "x", zipfile.ZIP_DEFLATED, allowZip64=True) as archive:
        archive.writestr(FORMAT["manifest"], body)
        for key, path in files.items():
            archive.write(path, archive_path(key))
    with sealed.open("xb") as target, plain.open("rb") as source:
        status = subprocess.run(["age", "-R", str(recipient)], stdin=source, stdout=target,
                                stderr=subprocess.DEVNULL, check=False)
    need(status.returncode == 0, "Age encryption failed")
    return sealed


def restore(sealed, work, identity, manifest, reports):
    plain = work / "check.zip"
    decrypt(sealed, plain, identity)
    with zipfile.ZipFile(plain) as archive:
        expected = [FORMAT["manifest"]] + [archive_path(r["id"]) for r in manifest["profiles"]]
        need(archive.namelist() == expected and parse(archive.read(FORMAT["manifest"])) == manifest, "Manifest mismatch")
        for entry in manifest["profiles"]:
            key = entry["id"]
            target = work / ("verified-" + key + ".sqlite")
            with archive.open(archive_path(key)) as src, target.open("xb") as dst:
                Snapshot.verify_stream(src, entry, dst)
            with closing(read_only(target)) as db:
                restored = read_back(db)
            need(restored == reports[key]["destination"], "Restored database differs")
            reports[key]["restored"] = restored
            target.unlink()


def write_private(path, data):
    with path.open("x", encoding="utf-8") as file:
        json.dump(data, file, ensure_ascii=False, sort_keys=True, indent=2)
        file.write("\n")
        file.flush()
        os.fsync(file.fileno())


def publish(target, report, backup, checkpoint, unchanged):
    target.mkdir(mode=0o700, exist_ok=False)
    created = []
    try:
        # Exclusive names. READY is the last operation and the only commit marker.
        for filename, path in (("parity.json", report), ("Soldi.bundle.age", backup)):
            if not path:
                continue
            with (target / filename).open("xb") as dst, path.open("rb") as src:
                created.append(dst.name)
                shutil.copyfileobj(src, dst, CHUNK)
                dst.flush()
                os.fsync(dst.fileno())
            need(digest_file(target / filename) == digest_file(path), "Output verification failed")
            checkpoint("publishing")
        unchanged()
        with (target / "READY").open("x") as marker:
            created.append(marker.name)
            marker.write("Verified simulation\n" if backup is None else "Verified encrypted backup\n")
            marker.flush()
            os.fsync(marker.fileno())
        fd = os.open(target, os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
    except BaseException:
        for path in reversed(created):
            Path(path).unlink(missing_ok=True)
        target.rmdir()
        raise


def convert(source, dest, identity, *, source_key=None, dry_run=False, synthetic=False, checkpoint=lambda _: None,
            verified_dry_run=None):
    need(sys.version_info >= (3, 11), "Python 3.11 or newer required")
    need(not dest.exists() and not dest.is_symlink() and dest.parent.is_dir(), "A new destination is required")
    need(not dest.resolve().is_relative_to(source.resolve()), "Output must be outside the source")
    need(not identity.is_symlink() and identity.is_file() and identity.stat().st_mode & 0o077 == 0, "Protect the age key with mode 600")
    if source_key:
        need(source_key.is_file() and source_key.stat().st_mode & 0o077 == 0, "Protect the source key with mode 600")
    baseline = None
    if verified_dry_run is not None:
        marker = verified_dry_run.parent / "READY"
        need(not dry_run and not verified_dry_run.is_symlink() and verified_dry_run.is_file() and
             not marker.is_symlink() and marker.is_file() and marker.read_text() == "Verified simulation\n",
             "A complete dry run is required")
        baseline = parse(verified_dry_run.read_bytes())
        need(isinstance(baseline, dict) and baseline.get("result") == "simulation" and baseline.get("unresolved") == [],
             "Invalid dry run")
    product = PRODUCT + (".qa" if synthetic else "")
    public = subprocess.run(["age-keygen", "-y", str(identity.resolve())], stdin=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, stdout=subprocess.PIPE, check=False)
    need(public.returncode == 0 and public.stdout.startswith(b"age1pq1") and len(public.stdout.split()) == 1,
         "Use exactly one hybrid age identity")
    with tempfile.TemporaryDirectory(dir=dest.parent.resolve(), prefix=".soldi-private-") as directory:
        work = Path(directory)
        recipient = work / "recipient.txt"
        recipient.write_bytes(public.stdout)
        snapshot = Snapshot(source, work, source_key, synthetic)
        if baseline is not None:
            need(baseline.get("sourceRevisionSha256") == snapshot.start and baseline.get("product") == product,
                 "Source changed since simulation. Start again with a fresh copy")
        checkpoint("snapshot")
        created = time.time_ns() // 1_000_000
        manifest = {"format": int(FORMAT["format"]), "product": product, "createdAtMs": created, "initialImport": True,
                    "active": snapshot.profile_id(snapshot.active), "profiles": []}
        reports, files = {}, {}
        for number, p in enumerate(snapshot.profiles, 1):
            key = snapshot.profile_id(p["id"])
            files[key] = work / (key + ".sqlite")
            writer = None
            try:
                with snapshot.database(p["id"]) as old, closing(sqlite3.connect(files[key])) as db:
                    schema(db)
                    writer = Writer(old, db, key)
                    writer.put("local_identity", 1, product, key, p["name"], count(p["generation"]))
                    writer.put("local_history", local(key, "initial", snapshot.start), snapshot.created, "Financial archive imported")
                    by_uuid = finance(writer, snapshot.prefix)
                    project_preferences(writer, by_uuid)
                    reports[key] = writer.report()
                    reports[key]["sourceGeneration"] = p["generation"]
                    db.commit()
                with closing(read_only(files[key])) as db:
                    destination = read_back(db)
                need(destination == reports[key]["sourceProjection"], "Unexplained difference from source")
                reports[key]["destination"] = destination
                manifest["profiles"].append({"id": key, "bytes": files[key].stat().st_size, "sha256": digest_file(files[key])})
            except Exception as error:
                # Do not expose SQL, raw labels, URI, balances, credentials or filenames in terminal output.
                field = f" · local attachment {writer.private_issue}" if writer and writer.private_issue else ""
                detail = str(error) if isinstance(error, Blocked) else type(error).__name__
                raise Blocked(f"Profile {number} ({key}){field} · {detail}") from None
            checkpoint("profile")
        sealed = seal(files, manifest, work, recipient)
        checkpoint("sealed")
        restore(sealed, work, identity, manifest, reports)
        report = {"result": "simulation" if dry_run else "verified", "product": product, "active": manifest["active"],
                  "sourceRevisionSha256": snapshot.start, "backupCreatedAtMs": snapshot.created, "createdAtMs": created,
                  "profiles": reports, "unresolved": [], "excludedArchiveCount": len(snapshot.manifest["archives"]),
                  "excludedNonFinancialFiles": len(snapshot.manifest.get("attachments", [])),
                  "archiveRevisions": [r["revision"] for r in snapshot.manifest["archives"]],
                  "excludedClasses": ["Access credentials and consent", "External account identifiers for mail",
                                      "Address books and unrelated data", "External synchronization state"],
                  "transforms": ["Local identifiers", "ISO instants converted to integer UTC milliseconds",
                                 "Civil dates preserved", "128 KiB original file chunks"]}
        if baseline is not None:
            def stable(data):
                return {k:v for k,v in data.items() if k not in ("result", "createdAtMs")}
            need(stable(baseline) == stable(report), "Projection changed since simulation. Review the new copy")
            report["matchedDryRun"] = True
        if not dry_run:
            report["backupSha256"] = digest_file(sealed)
        summary = work / "parity.json"
        write_private(summary, report)
        checkpoint("verified")
        snapshot.unchanged()
        publish(dest, summary, None if dry_run else sealed, checkpoint, snapshot.unchanged)
        return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path, help="New directory on an encrypted private volume")
    parser.add_argument("--identity", required=True, type=Path, help="Hybrid age identity file, never its contents")
    parser.add_argument("--source-key", type=Path, help="Identity file for an encrypted source")
    parser.add_argument("--dry-run", action="store_true", help="Complete the round trip, retain only the private report")
    parser.add_argument("--verified-dry-run", type=Path, help="Require a matching verified simulation parity.json")
    parser.add_argument("--issues", type=Path, help="Exclusive private file for a blocking diagnostic")
    args = parser.parse_args()
    os.umask(0o077)

    def interrupted(*_):
        raise KeyboardInterrupt
    signal.signal(signal.SIGTERM, interrupted)
    try:
        convert(args.source, args.out, args.identity, source_key=args.source_key, dry_run=args.dry_run,
                verified_dry_run=args.verified_dry_run)
    except (Exception, KeyboardInterrupt) as error:
        issue = str(error) if isinstance(error, Blocked) else type(error).__name__
        if args.issues and not args.issues.resolve().is_relative_to(args.source.resolve()):
            try:
                write_private(args.issues, {"result": "blocked", "unresolved": [issue]})
            except OSError:
                print("Private diagnostic path unavailable. Existing files are preserved.", file=sys.stderr)
        print("Blocked. Keep the originals and review the private diagnostic.", file=sys.stderr)
        return 2
    print("Simulation verified." if args.dry_run else "Encrypted backup verified.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
