"""Explicit, digest-pinned ONNX PAD policy. No model or profile is built in."""

import hashlib
import hmac
import json
import math
import os
import re
from dataclasses import dataclass
from pathlib import Path
from types import MappingProxyType
from typing import Any, Mapping

import cv2
import numpy as np


class PadUnavailable(Exception):
    pass


def digest(data):
    return hashlib.sha256(data).hexdigest()


def pinned_bytes(path, expected, limit):
    if not re.fullmatch(r"[0-9a-f]{64}", expected):
        raise PadUnavailable()
    with Path(path).open("rb") as stream:
        data = stream.read(limit + 1)
    if len(data) > limit or not hmac.compare_digest(digest(data), expected):
        raise PadUnavailable()
    return data


def unique_fields(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise PadUnavailable()
        result[key] = value
    return result


def fingerprint(profile_sha, quality, embedding, limits):
    policy = {"pipeline": "attendance-v1", "profileSha256": profile_sha,
              "quality": quality, "embedding": embedding, "limits": limits}
    return digest(json.dumps(policy, sort_keys=True, separators=(",", ":"),
                             allow_nan=False).encode("ascii"))


def finite_number(value):
    return type(value) in (int, float) and math.isfinite(value)


def minifas_crop_bounds(shape, bbox):
    height, width = shape[:2]
    x1, y1, x2, y2 = map(float, bbox)
    if not (0 <= x1 < x2 <= width and 0 <= y1 < y2 <= height):
        raise PadUnavailable()
    # Match the upstream detector's integer xywh conversion (inclusive extent).
    x, y, w, h = int(x1), int(y1), int(x2 - x1 + 1), int(y2 - y1 + 1)
    scale = min(2.7, (height - 1) / h, (width - 1) / w)

    def interval(origin, side, limit):
        center = origin + side / 2
        radius = side * scale / 2
        lo, hi = center - radius, center + radius
        if lo < 0:
            hi -= lo
            lo = 0
        if hi > limit - 1:
            lo -= hi - limit + 1
            hi = limit - 1
        return int(lo), int(hi) + 1

    left, right = interval(x, w, width)
    top, bottom = interval(y, h, height)
    if scale <= 0 or not (0 <= left < right <= width and 0 <= top < bottom <= height):
        raise PadUnavailable()
    return left, top, right, bottom


@dataclass(frozen=True, init=False, eq=False)
class PadModel:
    schema: int
    config: Mapping[str, Any]
    profile_sha: str
    session: Any

    INTERPOLATION = MappingProxyType({"linear": cv2.INTER_LINEAR, "area": cv2.INTER_AREA,
                                      "nearest": cv2.INTER_NEAREST, "cubic": cv2.INTER_CUBIC})

    def __init__(self, config, profile_sha, artifact, session_factory):
        required = {"schema", "artifactSha256", "input", "output", "width", "height", "layout",
                    "color", "region", "interpolation", "scale", "mean", "std",
                    "outputKind", "classes", "liveIndex", "threshold"}
        schema = config.get("schema")
        if type(schema) is not int or schema not in (1, 2):
            raise PadUnavailable()
        if schema == 2:
            required.add("decision")
        if set(config) != required:
            raise PadUnavailable()
        c = config
        if schema == 2 and (c["region"] != "minifas-2.7-shift-inward"
                            or c["outputKind"] != "probability"
                            or c["decision"] != "argmax-and-threshold"):
            raise PadUnavailable()
        if any(type(c[key]) is not int or not 1 <= c[key] <= 1024 for key in ("width", "height", "classes")):
            raise PadUnavailable()
        if (c["layout"] not in ("NCHW", "NHWC") or c["color"] not in ("RGB", "BGR")
                or (schema == 1 and c["region"] not in ("clipped-face-box", "full-frame"))
                or c["interpolation"] not in self.INTERPOLATION
                or c["outputKind"] not in ("probability", "softmax-logits", "sigmoid-logit")
                or type(c["liveIndex"]) is not int or not 0 <= c["liveIndex"] < c["classes"]
                or (c["outputKind"] == "sigmoid-logit" and c["classes"] != 1)
                or (c["outputKind"] == "softmax-logits" and c["classes"] < 2)
                or not finite_number(c["threshold"]) or not 0 < c["threshold"] <= 1
                or not finite_number(c["scale"]) or not 0 < c["scale"] <= 1024):
            raise PadUnavailable()
        for key in ("mean", "std"):
            if not isinstance(c[key], list) or len(c[key]) != 3 or not all(map(finite_number, c[key])):
                raise PadUnavailable()
        if any(not 1e-8 <= x <= 1e8 for x in c["std"]) or any(abs(x) > 1e8 for x in c["mean"]):
            raise PadUnavailable()
        if schema == 2 and (
                (c["width"], c["height"], c["layout"], c["color"], c["interpolation"]) != (80, 80, "NCHW", "BGR", "linear")
                or (c["scale"], c["mean"], c["std"]) != (1, [0, 0, 0], [1, 1, 1])
                or (c["classes"], c["liveIndex"]) != (3, 1)):
            raise PadUnavailable()
        session = session_factory(artifact, providers=["CPUExecutionProvider"])
        shape = [1, c["height"], c["width"], 3] if c["layout"] == "NHWC" else [1, 3, c["height"], c["width"]]
        self._check_node(session.get_inputs(), c["input"], shape)
        self._check_node(session.get_outputs(), c["output"], [1, c["classes"]])
        object.__setattr__(self, "schema", schema)
        object.__setattr__(self, "config", MappingProxyType(dict(c, mean=tuple(c["mean"]), std=tuple(c["std"]))))
        object.__setattr__(self, "profile_sha", profile_sha)
        object.__setattr__(self, "session", session)

    @staticmethod
    def _check_node(nodes, name, shape):
        if (len(nodes) != 1 or nodes[0].name != name or nodes[0].type != "tensor(float)"
                or len(nodes[0].shape) != len(shape) or list(nodes[0].shape[1:]) != shape[1:]
                or (type(nodes[0].shape[0]) is int and nodes[0].shape[0] != 1)):
            raise PadUnavailable()

    def evaluate(self, image, bbox):
        c = self.config
        if c["region"] == "clipped-face-box":
            h, w = image.shape[:2]
            x1, y1, x2, y2 = map(float, bbox)
            image = image[max(0, math.floor(y1)):min(h, math.ceil(y2)),
                          max(0, math.floor(x1)):min(w, math.ceil(x2))]
        elif self.schema == 2:
            left, top, right, bottom = minifas_crop_bounds(image.shape, bbox)
            image = image[top:bottom, left:right]
        if not image.size:
            raise PadUnavailable()
        resized = cv2.resize(image, (c["width"], c["height"]), interpolation=self.INTERPOLATION[c["interpolation"]])
        if c["color"] == "RGB":
            resized = resized[:, :, ::-1]
        tensor = ((resized.astype(np.float32) * c["scale"] - np.asarray(c["mean"], dtype=np.float32))
                  / np.asarray(c["std"], dtype=np.float32))
        if c["layout"] == "NCHW":
            tensor = tensor.transpose(2, 0, 1)
        inputs = np.ascontiguousarray(tensor[None, ...], dtype=np.float32)
        values = np.asarray(self.session.run([c["output"]], {c["input"]: inputs})[0], dtype=np.float64)
        if values.shape != (1, c["classes"]) or not np.isfinite(values).all():
            raise PadUnavailable()
        values = values[0]
        score = float(values[c["liveIndex"]])
        if c["outputKind"] == "softmax-logits":
            weights = np.exp(values - values.max())
            score = float(weights[c["liveIndex"]] / weights.sum())
        elif c["outputKind"] == "sigmoid-logit":
            score = float(np.exp(-np.logaddexp(0, -score)))
        elif np.any((values < 0) | (values > 1)):
            raise PadUnavailable()
        if not math.isfinite(score) or not 0 <= score <= 1:
            raise PadUnavailable()
        accepted = score >= c["threshold"]
        if self.schema == 2:
            if not math.isclose(float(values.sum()), 1, rel_tol=0, abs_tol=1e-6):
                raise PadUnavailable()
            accepted = accepted and int(np.argmax(values)) == c["liveIndex"]
        return score, accepted

    def score(self, image, bbox):
        return self.evaluate(image, bbox)[0]


def load_pad(profile_path, profile_sha, artifact_path):
    try:
        content = pinned_bytes(profile_path, profile_sha, 64 * 1024)
        config = json.loads(content, object_pairs_hook=unique_fields)
        artifact = pinned_bytes(artifact_path, config["artifactSha256"], 128 * 1024 * 1024)
        from onnxruntime import InferenceSession

        # ORT executes the verified bytes, not a second read of the artifact path.
        return PadModel(config, profile_sha, artifact, InferenceSession)
    except Exception:
        raise PadUnavailable() from None


def configured_pad():
    settings = tuple(os.getenv(name, "").strip() for name in
                     ("ATTENDANCE_PAD_PROFILE", "ATTENDANCE_PAD_PROFILE_SHA256", "ATTENDANCE_PAD_ONNX"))
    if not all(settings):
        raise PadUnavailable()
    return load_pad(*settings)