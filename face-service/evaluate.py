"""Replay score-only, identity-disjoint Solips pilot trials without models or services."""

import argparse
import csv
import hashlib
import io
import json
import math
import re
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path


FIELDS = (
    "attempt_id", "split", "kind", "species", "actor_id", "target_id",
    "top1_id", "top1_score", "top2_score", "pad_score", "pad_eligible",
)
SPLITS = ("calibration", "holdout")
KINDS = ("genuine", "impostor", "attack")
BONAFIDE = KINDS[:2]
PERSON = re.compile(r"p[0-9]{3}")
SPECIES = re.compile(r"[a-z][a-z0-9-]{0,31}")
EPSILON = 1e-6  # Match the inclusive Java score and margin comparisons.
GRID = tuple(i / 100 for i in range(1, 101))


@dataclass(frozen=True)
class Trial:
    split: str
    kind: str
    species: str
    actor: str
    target: str
    winner: str
    top1: float | None
    top2: float | None
    pad: float | None
    eligible: bool | None

    def matches(self, threshold, margin):
        return self.top1 is not None and self.top1 >= threshold - EPSILON and (
            self.top2 is None or self.top1 - self.top2 >= margin - EPSILON
        )

    def passes_pad(self, threshold):
        return self.pad is not None and self.eligible and self.pad >= threshold


def bounded(value, lower, upper):
    x = float(value)
    if not math.isfinite(x) or not lower <= x <= upper:
        raise ValueError
    return x


def read_attempts(raw):
    stream = io.StringIO(raw.decode("utf-8-sig"), newline="")
    reader = csv.reader(stream, strict=True)
    if tuple(next(reader, ())) != FIELDS:
        raise ValueError("CSV header must match the v1 attempt schema")
    seen, trials = set(), []
    for row in reader:
        line = reader.line_num

        def require(condition, message):
            if not condition:
                raise ValueError(f"CSV line {line}: {message}")

        require(len(row) == len(FIELDS), "wrong number of columns")
        attempt, split, kind, species, actor, target, winner, first, second, pad, eligible = row
        require(re.fullmatch(r"a[0-9]{5}", attempt) and attempt not in seen,
                "attempt code must be valid and unique")
        seen.add(attempt)
        require(split in SPLITS and kind in KINDS, "invalid split or kind")
        require(PERSON.fullmatch(actor), "invalid actor code")
        require(not winner or PERSON.fullmatch(winner), "invalid top1 code")
        require(not target or PERSON.fullmatch(target), "invalid target code")
        require(bool(first) == bool(winner) and (not second or first), "incomplete recognition response")
        require((pad and eligible in {"0", "1"}) or (not pad and not eligible), "incomplete PAD response")
        if kind == "attack":
            require(SPECIES.fullmatch(species) and target and not first,
                    "attacks require a species and target, and must not contain recognition scores")
        else:
            require(not species and target == (actor if kind == "genuine" else ""),
                    "invalid bona fide target or species")
        try:
            top1 = bounded(first, -1, 1) if first else None
            top2 = bounded(second, -1, 1) if second else None
            pad_score = bounded(pad, 0, 1) if pad else None
        except ValueError:
            raise ValueError(f"CSV line {line}: invalid or out-of-range score") from None
        require(top2 is None or top1 >= top2, "top2 exceeds top1")
        trials.append(Trial(split, kind, species, actor, target, winner, top1, top2, pad_score,
                            eligible == "1" if eligible else None))
    return trials


def validate_design(trials, synthetic):
    groups = {split: defaultdict(list) for split in SPLITS}
    actors = {split: set() for split in SPLITS}
    for t in trials:
        groups[t.split][t.kind].append(t)
        actors[t.split].add(t.actor)
    if actors["calibration"] & actors["holdout"]:
        raise ValueError("actor identities must be disjoint across splits")
    count = sum(map(len, actors.values()))
    if not synthetic and not 20 <= count <= 30:
        raise ValueError("the consented pilot requires 20-30 distinct adults across both splits")

    species_sets, galleries = [], {}
    for split, group in groups.items():
        gallery = {t.actor for t in group["genuine"]}
        galleries[split] = gallery
        unknown = {t.actor for t in group["impostor"]}
        if gallery & unknown:
            raise ValueError(f"{split}: impostor actors must be outside the enrolled gallery")
        if any(t.target not in gallery for t in group["attack"]):
            raise ValueError(f"{split}: attack targets must be enrolled in the same split")
        for kind in BONAFIDE:
            for t in group[kind]:
                if t.top1 is not None and (t.winner not in gallery or (t.top2 is not None) != (len(gallery) > 1)):
                    raise ValueError(f"{split}: scored recognition needs a gallery winner and runner-up if multi-ID")
            minimum = 1 if synthetic else 5
            for attr in ("top1", "pad"):
                if len({t.actor for t in group[kind] if getattr(t, attr) is not None}) < minimum:
                    raise ValueError(f"{split}: insufficient responding {kind} identities for recognition or PAD")
        attacks = defaultdict(list)
        for t in group["attack"]:
            attacks[t.species].append(t)
        if not attacks:
            raise ValueError(f"{split}: at least one attack species is required")
        for attempts in attacks.values():
            scored = [t for t in attempts if t.pad is not None]
            distinct_minimum = 1 if synthetic else 3
            if (len(scored) < (1 if synthetic else 5) or len({t.actor for t in scored}) < distinct_minimum
                    or len({t.target for t in scored}) < distinct_minimum):
                raise ValueError(f"{split}: insufficient PAD responses, actors or targets in an attack species")
        species_sets.append(set(attacks))
    if species_sets[0] != species_sets[1]:
        raise ValueError("the same attack species must be represented in both splits")
    return groups, galleries, sorted(species_sets[0]), actors


def rate(numerator, denominator):
    return {"numerator": numerator, "denominator": denominator,
            "rate": numerator / denominator if denominator else None}


def recognition(group, threshold, margin):
    genuine, impostor = group["genuine"], group["impostor"]
    accepted = [t for t in genuine if t.matches(threshold, margin)]
    correct = sum(t.winner == t.actor for t in accepted)
    return {
        "far": rate(sum(t.matches(threshold, margin) for t in impostor), len(impostor)),
        "frr": rate(len(genuine) - correct, len(genuine)),
        "genuine_wrong_identity": rate(len(accepted) - correct, len(genuine)),
        "genuine_rejection": rate(len(genuine) - len(accepted), len(genuine)),
        "genuine_no_response": rate(sum(t.top1 is None for t in genuine), len(genuine)),
        "impostor_no_response": rate(sum(t.top1 is None for t in impostor), len(impostor)),
    }


def pad_metrics(group, threshold, species):
    def measure(attempts, is_attack):
        scored = [t for t in attempts if t.pad is not None]
        errors = sum(t.passes_pad(threshold) == is_attack for t in scored)
        name = "apcer" if is_attack else "bpcer"
        return {name: rate(errors, len(scored)),
                "observed_errors_per_attempt": rate(errors, len(attempts)),
                "no_response": rate(len(attempts) - len(scored), len(attempts))}

    bona_fide = group["genuine"] + group["impostor"]
    return {"bona_fide": measure(bona_fide, False), "attack_species": {
        label: measure([t for t in group["attack"] if t.species == label], True) for label in species
    }}


def evaluate(raw, *, dataset, baseline_score, margin, pad_threshold, max_far, policy_id):
    groups, galleries, species, actors = validate_design(read_attempts(raw), dataset == "synthetic")
    calibration, holdout = (groups[split] for split in SPLITS)
    thresholds = sorted(set(GRID) | {baseline_score})
    rec_curve = [{"threshold": point, **recognition(calibration, point, margin)} for point in thresholds]
    pad_curve = [{"threshold": point, **pad_metrics(calibration, point, species)}
                 for point in sorted(set(GRID) | {pad_threshold})]
    candidate = None
    status = "synthetic_no_candidate" if dataset == "synthetic" else "no_feasible_candidate"
    if dataset != "synthetic":
        feasible = [point for point in rec_curve if point["far"]["rate"] <= max_far and point["frr"]["rate"] < 1]
        if feasible:
            best = min(feasible, key=lambda p: (p["frr"]["rate"], p["far"]["rate"], -p["threshold"]))
            threshold = best["threshold"]
            candidate = {"threshold": threshold, "margin": margin,
                         "calibration": recognition(calibration, threshold, margin),
                         "holdout": recognition(holdout, threshold, margin)}
            status = "pilot_candidate_not_deployment_recommendation"
    report = {
        "protocol_version": 1, "dataset": dataset, "policy_id": policy_id,
        "input_sha256": hashlib.sha256(raw).hexdigest(),
        "settings": {"baseline_score": baseline_score, "margin": margin, "pad_threshold": pad_threshold,
                     "max_far": max_far, "recognition_epsilon": EPSILON},
        "candidate_status": status, "recognition_candidate": candidate,
        "splits": {split: {"distinct_actors": len(actors[split]), "gallery_size": len(galleries[split]),
                           "attempt_counts": dict(Counter(t.kind for kind in KINDS for t in group[kind])),
                           "recognition_baseline": recognition(group, baseline_score, margin),
                           "pad_at_fixed_threshold": pad_metrics(group, pad_threshold, species)}
                   for split, group in groups.items()},
        "calibration_curves": {"recognition": rec_curve, "pad": pad_curve},
    }
    return report


def render_svg(report):
    """Draw two fixed-scale calibration plots with no external assets."""
    curves = report["calibration_curves"]
    rec = curves["recognition"]
    pad = curves["pad"]
    palette = ("#165d9c", "#ac3c14", "#24723e", "#77519b", "#785c1c")
    pad_lines = [("BPCER", [p["bona_fide"]["bpcer"]["rate"] for p in pad])]
    for label in pad[0]["attack_species"]:
        pad_lines.append((f"APCER: {label}", [p["attack_species"][label]["apcer"]["rate"] for p in pad]))
    height = 590 + 19 * len(pad_lines)
    svg = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 760 {height}" role="img">',
           f'<title>Solips calibration curves ({report["dataset"]})</title>',
           '<desc>Recognition FAR and FRR, then PAD BPCER and APCER by species. Holdout is not swept.</desc>',
           f'<rect width="760" height="{height}" fill="white"/>',
           '<g font-family="sans-serif" font-size="13" fill="#173029">']
    for y, title, points, series in (
        (20, "Recognition (fixed margin)", rec, [(x.upper(), [p[x]["rate"] for p in rec])
                                                   for x in ("far", "frr")]),
        (325, "Presentation attack detection (responding attempts)", pad, pad_lines),
    ):
        svg.append(f'<text x="58" y="{y + 16}" font-weight="bold">{title}</text>')
        for tick in range(0, 101, 25):
            ty = y + 208 - tick * 1.6
            tx = 58 + tick * 6.55
            svg.extend([f'<path d="M58 {ty:g}H713" stroke="#dce5e3"/>',
                        f'<text x="52" y="{ty + 4:g}" text-anchor="end">{tick}%</text>',
                        f'<text x="{tx:g}" y="{y + 227}" text-anchor="middle">{tick / 100:g}</text>'])
        svg.append(f'<text x="386" y="{y + 246}" text-anchor="middle">Threshold</text>')
        for i, (label, values) in enumerate(series):
            color = palette[i % len(palette)]
            dash = f' stroke-dasharray="{2 + i // len(palette)} 3"' if i >= len(palette) else ""
            points_attr = " ".join(f'{58 + p["threshold"] * 655:.2f},{y + 208 - v * 160:.2f}'
                                   for p, v in zip(points, values))
            ly = y + 262 + i * 19
            svg.extend([f'<polyline points="{points_attr}" fill="none" stroke="{color}" stroke-width="2"{dash}/>',
                        f'<path d="M58 {ly}H83" stroke="{color}" stroke-width="2"{dash}/>',
                        f'<text x="90" y="{ly + 4}">{label}</text>'])
    return "\n".join(svg + ["</g></svg>", ""])


def positive_unit(value):
    x = bounded(value, 0, 1)
    if x == 0:
        raise ValueError
    return x


def positive_margin(value):
    x = bounded(value, 0, 2)
    if x == 0:
        raise ValueError
    return x


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("attempts", type=Path, help="local v1 attempt CSV")
    parser.add_argument("--output-dir", type=Path, required=True, help="new local directory for JSON and SVG")
    parser.add_argument("--dataset", choices=("synthetic", "consented"), required=True)
    parser.add_argument("--baseline-score", type=positive_unit, required=True)
    parser.add_argument("--margin", type=positive_margin, required=True)
    parser.add_argument("--pad-threshold", type=positive_unit, required=True)
    parser.add_argument("--max-far", type=lambda x: bounded(x, 0, 1), help="predeclared calibration FAR cap")
    parser.add_argument("--policy-id", required=True, help="64 lowercase hex digits identifying the frozen policy")
    args = parser.parse_args(argv)
    if not re.fullmatch(r"[0-9a-f]{64}", args.policy_id):
        parser.error("--policy-id must be 64 lowercase hex digits")
    if args.dataset == "consented" and args.max_far is None:
        parser.error("--max-far must be specified for a consented pilot")
    try:
        raw = args.attempts.read_bytes()
    except OSError:
        parser.error("could not read the local attempt CSV")
    try:
        report = evaluate(raw, dataset=args.dataset, baseline_score=args.baseline_score,
                          margin=args.margin, pad_threshold=args.pad_threshold,
                          max_far=args.max_far, policy_id=args.policy_id)
    except UnicodeDecodeError:
        parser.error("attempt CSV must be valid UTF-8")
    except csv.Error:
        parser.error("malformed attempt CSV")
    except ValueError as exc:
        parser.error(str(exc))
    try:
        args.output_dir.mkdir()
        (args.output_dir / "report.json").write_text(json.dumps(report, indent=2, sort_keys=True) + "\n",
                                                     encoding="utf-8", newline="\n")
        (args.output_dir / "curves.svg").write_text(render_svg(report), encoding="utf-8", newline="\n")
    except OSError:
        parser.error("could not write report artifacts; choose a new writable output directory")


if __name__ == "__main__":
    main()
