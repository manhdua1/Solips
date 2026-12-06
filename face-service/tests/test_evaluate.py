import csv
import io
import json
import subprocess
import sys
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from shutil import rmtree
from uuid import uuid4

from evaluate import FIELDS, evaluate, read_attempts


SETTINGS = dict(baseline_score=0.6, margin=0.08, pad_threshold=0.5, max_far=0,
                policy_id="a" * 64)


def csv_bytes(rows):
    stream = io.StringIO(newline="")
    writer = csv.writer(stream, lineterminator="\n")
    writer.writerow(FIELDS)
    writer.writerows((f"a{i:05d}", *row) for i, row in enumerate(rows, 1))
    return stream.getvalue().encode("ascii")


def fixture_rows():
    for split, (a, b, c) in zip(("calibration", "holdout"),
                                (("p001", "p002", "p003"), ("p004", "p005", "p006"))):
        yield (split, "genuine", "", a, a, a, "0.5999995", "0.52", "0.5", "1")
        yield (split, "genuine", "", b, b, a, "0.8", "0.6", "0.9", "1")
        yield (split, "genuine", "", a, a, "", "", "", "", "")
        yield (split, "impostor", "", c, "", a, "0.9", "0.85", "0.9", "0")
        yield (split, "impostor", "", c, "", a, "0.95", "0.6", "0.6", "1")
        yield (split, "impostor", "", c, "", "", "", "", "0.1", "1")
        yield (split, "attack", "print", a, b, "", "", "", "0.51", "1")
        yield (split, "attack", "print", a, b, "", "", "", "0.9", "0")
        yield (split, "attack", "print", a, b, "", "", "", "", "")
        yield (split, "attack", "replay", b, a, "", "", "", "0.3", "1")


def pilot_shape(holdout_impostor="0.9", calibration_impostor="0.5"):
    # Artificial scores sized to exercise the real-data gate and selection rule.
    for split, base in (("calibration", 0), ("holdout", 10)):
        impostor = calibration_impostor if base == 0 else holdout_impostor
        for i in range(1, 6):
            known = f"p{base + i:03d}"
            unknown = f"p{base + i + 5:03d}"
            yield (split, "genuine", "", known, known, known, "0.7", "0.2", "0.8", "1")
            yield (split, "impostor", "", unknown, "", known, impostor, "0.2", "0.8", "1")
            yield (split, "attack", "print", unknown, known, "", "", "", "0.2", "1")


class TestScoreEvaluation(unittest.TestCase):
    def report(self, rows, dataset="synthetic"):
        return evaluate(csv_bytes(rows), dataset=dataset, **SETTINGS)

    def test_counts_wrong_identity_margin_and_fail_closed_attempts(self):
        report = self.report(fixture_rows())
        self.assertEqual(report["candidate_status"], "synthetic_no_candidate")
        self.assertIsNone(report["recognition_candidate"])
        match = report["splits"]["holdout"]["recognition_baseline"]
        for metric, numerator in (("frr", 2), ("far", 1), ("genuine_wrong_identity", 1),
                                  ("genuine_rejection", 1), ("genuine_no_response", 1),
                                  ("impostor_no_response", 1)):
            with self.subTest(metric=metric):
                self.assertEqual(match[metric], dict(numerator=numerator, denominator=3, rate=numerator / 3))

    def test_pad_argmax_species_and_non_response_denominators(self):
        pad = self.report(fixture_rows())["splits"]["holdout"]["pad_at_fixed_threshold"]
        self.assertEqual(pad["bona_fide"]["bpcer"]["rate"], 2 / 5)
        self.assertEqual(pad["bona_fide"]["no_response"]["rate"], 1 / 6)
        attack = pad["attack_species"]["print"]
        self.assertEqual(attack["apcer"], dict(numerator=1, denominator=2, rate=0.5))
        self.assertEqual(attack["observed_errors_per_attempt"]["rate"], 1 / 3)
        self.assertEqual(attack["no_response"]["rate"], 1 / 3)
        self.assertEqual(pad["attack_species"]["replay"]["apcer"]["rate"], 0)

    def test_single_candidate_omits_margin_but_multiple_candidates_require_runner_up(self):
        rows = [(*row[:7], "", *row[8:]) for row in fixture_rows() if row[4] not in {"p002", "p005"}
                and row[5] not in {"p002", "p005"}]
        for split, actor, target in (("calibration", "p003", "p001"), ("holdout", "p006", "p004")):
            rows.append((split, "attack", "print", actor, target, "", "", "", "0.51", "1"))
        self.assertEqual(self.report(rows)["splits"]["holdout"]["recognition_baseline"]["far"]["rate"], 2 / 3)
        rows = list(fixture_rows())
        rows[0] = (*rows[0][:7], "", *rows[0][8:])
        with self.assertRaisesRegex(ValueError, "runner-up"):
            self.report(rows)

    def test_candidate_uses_only_calibration_and_ties_choose_higher_threshold(self):
        first = self.report(pilot_shape("0.9"), "consented")["recognition_candidate"]
        second = self.report(pilot_shape("0.4"), "consented")["recognition_candidate"]
        self.assertEqual(first["threshold"], 0.7)
        self.assertEqual(second["threshold"], first["threshold"])
        self.assertEqual(second["calibration"], first["calibration"])
        self.assertEqual(first["holdout"]["far"]["rate"], 1)
        self.assertEqual(second["holdout"]["far"]["rate"], 0)
        self.assertIsNone(self.report(pilot_shape(calibration_impostor="0.9"),
                                      "consented")["recognition_candidate"])
        self.assertIsNone(self.report(pilot_shape())["recognition_candidate"])

    def test_rejects_small_or_leaky_designs(self):
        with self.assertRaisesRegex(ValueError, "20-30"):
            self.report(fixture_rows(), "consented")
        rows = list(fixture_rows())
        with self.assertRaisesRegex(ValueError, "disjoint"):
            self.report([*rows, ("holdout", "attack", "replay", "p001", "p004", "", "", "", "0.3", "1")])
        with self.assertRaisesRegex(ValueError, "same attack species"):
            self.report(rows[:-1])
        with self.assertRaisesRegex(ValueError, "insufficient PAD responses"):
            self.report([(*row[:-2], "", "") if row[2] == "print" else row for row in rows])
        with self.assertRaisesRegex(ValueError, "targets must be enrolled"):
            self.report([*rows, ("calibration", "attack", "replay", "p003", "p004", "", "", "", "0.3", "1")])
        concentrated = [(*row[:4], "p001", *row[5:]) if row[:2] == ("calibration", "attack") else row
                        for row in pilot_shape()]
        with self.assertRaisesRegex(ValueError, "insufficient PAD responses, actors or targets"):
            self.report(concentrated, "consented")

    def test_rejects_malformed_rows_without_echoing_csv_values(self):
        raw = csv_bytes(fixture_rows())
        for old, new, message in ((b"0.5999995", b"NaN", "out-of-range"), (b"0.52", b"0.75", "top2"),
                                   (b"a00002,", b"a00001,", "unique"),
                                   (b"0.5,1\n", b"0.5,\n", "incomplete PAD"),
                                   (b"pad_score", b"directory", "header")):
            with self.subTest(message=message), self.assertRaisesRegex(ValueError, message):
                read_attempts(raw.replace(old, new, 1))

    def test_cli_writes_deterministic_local_aggregate_artifacts(self):
        service = Path(__file__).resolve().parents[1]
        root = service / f".evaluation-test-{uuid4().hex}"
        root.mkdir()
        self.addCleanup(rmtree, root)
        attempts = root / "attempts.csv"
        attempts.write_bytes(csv_bytes(fixture_rows()))
        args = [sys.executable, "-I", "-S", str(service / "evaluate.py"), str(attempts),
                "--dataset", "synthetic", "--baseline-score", "0.6", "--margin", "0.08",
                "--pad-threshold", "0.5", "--policy-id", "a" * 64, "--output-dir"]
        for output in ("first", "second"):
            result = subprocess.run([*args, str(root / output)], capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stderr)
        for name in ("report.json", "curves.svg"):
            artifact = (root / "first" / name).read_bytes()
            self.assertEqual(artifact, (root / "second" / name).read_bytes())
            self.assertNotIn(b"p001", artifact)
            self.assertNotIn(b"a00001", artifact)
        report = json.loads((root / "first" / "report.json").read_bytes())
        self.assertEqual(report["dataset"], "synthetic")
        svg = ET.parse(root / "first" / "curves.svg")
        self.assertIn("APCER: replay", "".join(svg.getroot().itertext()))
        attempts.write_bytes(b"bad header\n")
        result = subprocess.run([*args, str(root / "invalid")], capture_output=True, text=True, timeout=10)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((root / "invalid").exists())
