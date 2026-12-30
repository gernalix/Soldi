"""Synthetic integration suite. Run only on the public workflow."""
import io
import json
import os
import sqlite3
import subprocess
import tempfile
import unittest
import zipfile
from contextlib import closing
from datetime import datetime
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
from zoneinfo import ZoneInfo

from contract import Blocked, digest_file, iso_ms, local, parse, read_only, sha, wire
from convert import convert
from source import Snapshot, decrypt, fingerprint
from synthetic import CHUNK_TABLE, FILE_TABLE, SECOND, TEST_MS, fixture, image, new_key


class Migration(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        os.umask(0o077)
        if os.environ.get("GITHUB_REPOSITORY") != "gernalix/Soldi" or os.environ.get("GITHUB_ACTIONS") != "true":
            raise RuntimeError("Run on the public workflow")

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.key = new_key(self.root)
        self.out = self.root / "result"

    def run_copy(self, source, output=None, **options):
        return convert(source, output or self.out, self.key, synthetic=True, **options)

    def verify(self, report, rows=10):
        self.assertEqual(len(report["profiles"]), 2)
        main = report["profiles"][report["active"]]
        for data in report["profiles"].values():
            self.assertEqual(data["unresolved"], [])
            self.assertEqual(data["sourceProjection"], data["destination"])
            self.assertEqual(data["destination"], data["restored"])
        self.assertEqual(main["sourceCounts"]["finance_transactions"], rows)
        self.assertEqual(main["sourceCounts"]["finance_transfers"], 1)
        self.assertEqual(main["transformations"]["confirmedTotalRetainedDespiteLines"], 1)
        self.assertEqual(main["transformations"]["verbatimHistoricalDocument"], 1)
        self.assertEqual(main["transformations"]["financialDocumentProjection"], 1)
        self.assertTrue(all(ts < report["backupCreatedAtMs"] for ts in main["latestBankReadingMs"].values()))
        self.assertEqual(len(main["restored"]["files"]), 4)
        self.assertEqual(sum(f["parts"] > 1 for f in main["restored"]["files"].values()), 2)
        self.assertIn("803.57", [r["balance"] for r in main["restored"]["balances"]])
        self.assertEqual(report["unresolved"], [])

    def test_roundtrip_every_table_and_original_byte(self):
        source = fixture(self.root / "data")
        original = fingerprint(source)
        simulation = self.root / "simulation"
        check = self.run_copy(source, simulation, dry_run=True)
        report = self.run_copy(source, verified_dry_run=simulation / "parity.json")
        self.assertTrue(report["matchedDryRun"])
        self.assertEqual(check["profiles"], report["profiles"])
        self.verify(report)
        self.assertEqual(original, fingerprint(source))
        self.assertTrue((self.out / "READY").is_file())
        sealed = self.out / "Soldi.bundle.age"
        self.assertEqual(digest_file(sealed), report["backupSha256"])
        self.assertTrue(sealed.read_bytes().startswith(b"age-encryption.org/v1"))
        plain = self.root / "check.zip"
        decrypt(sealed, plain, self.key)
        with zipfile.ZipFile(plain) as archive:
            self.assertTrue(parse(archive.read("manifest.json"))["initialImport"])
            for name in archive.namelist():
                body = archive.read(name)
                for marker in (b"DO_NOT_COPY_THIS_FIELD", b"content://", b"session_token", b"contact_fields", b"hub_preferences"):
                    self.assertNotIn(marker, body)
            dbfile = self.root / "main.sqlite"
            dbfile.write_bytes(archive.read("profiles/" + report["active"] + ".sqlite"))
        with closing(read_only(dbfile)) as db:
            def single(sql):
                return db.execute(sql).fetchone()[0]
            self.assertEqual("Studio North", single("SELECT counterparty FROM finance_transactions WHERE counterparty<>''"))
            self.assertEqual("Market Square", single("SELECT name FROM finance_stores"))
            self.assertEqual("Food & drink", single("SELECT category FROM finance_transactions WHERE from_receipt=1"))
            self.assertEqual("4826", single("SELECT last_four FROM finance_cards"))
            self.assertEqual(1, single("SELECT count(*) FROM bank_card_links"))
            self.assertEqual(2, single("SELECT count(*) FROM bank_archive_entries WHERE card_id IS NOT NULL"))
            self.assertEqual(1, single("SELECT count(*) FROM bank_matches"))
            self.assertEqual(1, single("SELECT count(*) FROM subscription_matches"))
            self.assertEqual(1, single("SELECT count(*) FROM mail_receipts WHERE transaction_id IS NOT NULL"))
            self.assertEqual("integer", single("SELECT typeof(occurred_at_ms) FROM finance_transactions LIMIT 1"))
            self.assertEqual("-42.80", single("SELECT amount FROM finance_transactions WHERE from_receipt=1"))
            self.assertEqual(1, single("SELECT count(*) FROM finance_recurrence_overrides WHERE skipped=1"))
            self.assertEqual(1, single("""SELECT count(*) FROM finance_attachments a JOIN finance_line_items i
                ON a.line_id=i.id AND a.transaction_id=i.transaction_id WHERE a.kind='PHOTO_ITEM'"""))
            for k, kind in enumerate(("PHOTO","PHOTO_ITEM")):
                data = b"".join(row[0] for row in db.execute("""SELECT p.content FROM local_document_parts p
                    JOIN finance_attachments a ON a.document_id=p.document WHERE a.kind=? ORDER BY p.part""", (kind,)))
                self.assertEqual(data, image(k))
        projection = report["profiles"][report["active"]]["restored"]
        self.assertEqual(sorted(r["balance"] for r in projection["balances"]), sorted(["700","3295.86","803.57"]))
        if path := os.environ.get("SYNTHETIC_REPORT"):
            Path(path).write_text(json.dumps(report, indent=2))

    def test_all_profiles_updated_and_repeat_is_idempotent(self):
        a = fixture(self.root / "a")
        b = fixture(self.root / "b", at=TEST_MS+60000, update=True)
        old = self.run_copy(a)
        new = self.run_copy(b, self.root / "new")
        repeated = self.run_copy(b, self.root / "again")
        self.verify(new, 11)
        self.assertNotEqual(old["sourceRevisionSha256"], new["sourceRevisionSha256"])
        self.assertEqual(new["profiles"], repeated["profiles"])
        for key in new["profiles"]:
            self.assertNotEqual(old["profiles"][key]["restored"]["balances"], new["profiles"][key]["restored"]["balances"])
        digest = fingerprint(self.out)
        with self.assertRaises(Blocked):
            self.run_copy(b)
        self.assertEqual(digest, fingerprint(self.out))

    def test_masked_card_is_reused_and_never_promoted_to_a_payment_default(self):
        def without_cards(db):
            db.execute("DELETE FROM finance_cards")
        report = self.run_copy(fixture(self.root / "no_cards", modify=without_cards))
        self.verify(report)
        main = report["profiles"][report["active"]]
        self.assertEqual(main["sourceCounts"]["finance_cards"], 0)
        self.assertEqual(main["transformations"]["maskedCardFromStatement"], 1)
        self.assertEqual(main["restored"]["tables"]["finance_cards"]["rows"], 1)
        self.assertEqual(main["restored"]["tables"]["bank_card_links"]["rows"], 1)
        plain = self.root / "inspect.zip"
        decrypt(self.out / "Soldi.bundle.age", plain, self.key)
        path = self.root / "observed.sqlite"
        with zipfile.ZipFile(plain) as archive:
            path.write_bytes(archive.read("profiles/" + report["active"] + ".sqlite"))
        with closing(read_only(path)) as db:
            row = db.execute("SELECT bank,last_four,account_id,number,manual_status,expiry FROM finance_cards").fetchone()
            self.assertEqual(tuple(row), ("North Bank", "4826", None, None, "", ""))
            self.assertEqual(db.execute("SELECT count(*) FROM bank_mapping WHERE card_id IS NOT NULL").fetchone()[0], 0)
            self.assertEqual(db.execute("SELECT count(DISTINCT card_id) FROM bank_archive_entries").fetchone()[0], 1)

    def test_simulation_leaves_report_only(self):
        result = self.run_copy(fixture(self.root / "data"), dry_run=True)
        self.verify(result)
        self.assertEqual(result["result"], "simulation")
        self.assertEqual({p.name for p in self.out.iterdir()}, {"READY", "parity.json"})

    def test_require_the_reviewed_simulation_and_recheck_while_publishing(self):
        old = fixture(self.root / "old")
        updated = fixture(self.root / "latest", at=TEST_MS+60000, update=True)
        preview = self.root / "preview"
        self.run_copy(old, preview, dry_run=True)
        path = preview / "parity.json"
        with self.assertRaisesRegex(Blocked, "changed since simulation"):
            self.run_copy(updated, verified_dry_run=path)
        self.assertFalse(self.out.exists())
        self.assertTrue(self.run_copy(old, self.root / "match", verified_dry_run=path)["matchedDryRun"])
        data = parse(path.read_bytes())
        data["profiles"][data["active"]]["restored"]["balances"].clear()
        path.write_text(wire(data))
        with self.assertRaisesRegex(Blocked, "Projection changed"):
            self.run_copy(old, verified_dry_run=path)
        self.assertFalse(self.out.exists())
        def change(stage):
            if stage == "publishing":
                with old.open("ab") as stream:
                    stream.write(b"changed")
        with self.assertRaisesRegex(Blocked, "changed"):
            self.run_copy(old, checkpoint=change)
        self.assertFalse(self.out.exists())

    def test_wal_replays_uncheckpointed_rows_and_does_not_change_source(self):
        source = fixture(self.root / "copy", wal=True, update=True)
        before = fingerprint(source)
        result = self.run_copy(source)
        self.verify(result, 11)
        self.assertEqual(before, fingerprint(source))
        wal = source / "profiles/personal.db-wal"
        wal.write_bytes(wal.read_bytes()[:-1])
        manifest = parse((source / "manifest.json").read_bytes())
        for row in manifest["members"]:
            if row["path"].endswith("personal.db-wal"):
                row.update(bytes=wal.stat().st_size, sha256=digest_file(wal))
        (source / "manifest.json").write_text(wire(manifest))
        with self.assertRaises(Blocked):
            self.run_copy(source, self.root / "damaged")

    def test_failed_or_interrupted_conversion_rolls_back(self):
        source = fixture(self.root / "data")
        before = fingerprint(source)
        for stage in ("snapshot", "profile", "sealed", "verified", "publishing"):
            def stop(name):
                if name == stage:
                    raise KeyboardInterrupt
            with self.assertRaises(KeyboardInterrupt):
                self.run_copy(source, checkpoint=stop)
            self.assertFalse(self.out.exists())
            self.assertFalse(list(self.root.glob(".soldi-private-*")))
            self.assertEqual(before, fingerprint(source))
        self.verify(self.run_copy(source))

    def test_space_and_changed_source_block_publication(self):
        source = fixture(self.root / "copy")
        with patch("source.shutil.disk_usage", return_value=SimpleNamespace(free=0)):
            with self.assertRaisesRegex(Blocked, "space"):
                self.run_copy(source)
        def change(name):
            if name == "verified":
                with source.open("ab") as stream:
                    stream.write(b"changed")
        with self.assertRaisesRegex(Blocked, "changed"):
            self.run_copy(source, checkpoint=change)
        self.assertFalse(self.out.exists())

    def test_unknown_schema_missing_media_duplicate_or_ambiguous_never_publish(self):
        mutations = [
            "PRAGMA user_version=31",
            "UPDATE room_master_table SET identity_hash='other'",
            "ALTER TABLE finance_cards ADD COLUMN unknown_field TEXT",
            "CREATE TABLE finance_unknown(id TEXT)",
            "DELETE FROM " + FILE_TABLE,
            "DELETE FROM " + CHUNK_TABLE + " WHERE part=1",
            "UPDATE " + FILE_TABLE + " SET sha256=lower(hex(zeroblob(32)))",
            "UPDATE finance_attachments SET kind='PHOTO_ITEM:unknown'",
            "UPDATE finance_line_items SET transactionId=2 WHERE uuid='fruit'",
            "INSERT INTO finance_transactions SELECT * FROM finance_transactions WHERE id=1",
            "INSERT INTO hub_tag_assignments VALUES(1,4)",
            "UPDATE finance_transactions SET occurredAt='not-an-instant'",
            "UPDATE finance_transactions SET amount='NaN'",
            "UPDATE finance_transfers SET targetTransactionId=1",
            "UPDATE hub_preferences SET json='?' WHERE namespace='soldi.banking.v1'",
            "UPDATE hub_preferences SET json=replace(json,'Green Basket','Edited') WHERE namespace LIKE 'soldi.banking.raw.v1.%'",
            "UPDATE hub_preferences SET json=replace(json,'north:one','north:missing') WHERE namespace='soldi.banking.v1'",
        ]
        for n, statement in enumerate(mutations):
            with self.subTest(case=n):
                source = fixture(self.root / str(n), modify=lambda db: db.execute(statement))
                original = fingerprint(source)
                with self.assertRaises(Blocked):
                    self.run_copy(source)
                self.assertEqual(fingerprint(source), original)
                self.assertFalse(self.out.exists())

    def test_production_reader_rejects_synthetic_signature_and_other_identities(self):
        source = fixture(self.root / "in")
        with self.assertRaisesRegex(Blocked, "identity"):
            convert(source, self.out, self.key)
        self.assertFalse(self.out.exists())
        with zipfile.ZipFile(source, "a") as out:
            out.writestr("../unexpected", b"no")
        with self.assertRaises(Blocked):
            self.run_copy(source)
        self.assertFalse((self.root / "unexpected").exists())

    def test_encrypted_source_and_wrong_identity(self):
        source = fixture(self.root / "original")
        encrypted = self.root / "protected.age"
        recipient = self.root / "public"
        recipient.write_bytes(subprocess.check_output(["age-keygen","-y",str(self.key)], stderr=subprocess.DEVNULL))
        with encrypted.open("xb") as target, source.open("rb") as stream:
            subprocess.run(["age","-R",str(recipient)],stdin=stream,stdout=target,check=True,stderr=subprocess.DEVNULL)
        (self.root / "other").mkdir()
        with self.assertRaisesRegex(Blocked, "decrypt"):
            self.run_copy(encrypted, source_key=new_key(self.root / "other"))
        self.verify(self.run_copy(encrypted, source_key=self.key))

    def test_dst_offsets_and_integer_precision(self):
        first = iso_ms("2026-10-25T02:30:00.789+02:00")
        second = iso_ms("2026-10-25T02:30:00.789+01:00")
        self.assertEqual(second-first, 3600000)
        self.assertEqual(iso_ms("2026-03-29T03:00:00+02:00")-iso_ms("2026-03-29T01:59:59.999+01:00"), 1)
        with self.assertRaises(Blocked):
            iso_ms("2026-10-25T02:30:00")
        self.assertEqual(iso_ms("1969-12-31T23:59:59.999999Z"), -1)
        for n, instant in enumerate((first, second)):
            source = fixture(self.root / str(n), at=instant)
            report = self.run_copy(source, self.root / f"dst{n}")
            self.verify(report)
            self.assertEqual(report["backupCreatedAtMs"], instant)


if __name__ == "__main__":
    unittest.main(verbosity=2)
