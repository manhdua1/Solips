import hashlib
import json
import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

import numpy as np
from fastapi.testclient import TestClient

import main
from attendance_pad import PadModel, PadUnavailable, digest, fingerprint, load_pad, minifas_crop_bounds
from tests.test_api import encode_image
from tests.test_face_engine import DummyFace, create_test_image


class TestAttendanceInference(unittest.TestCase):
    def setUp(self):
        self.frame = encode_image(create_test_image(), ".png")
        self.face = DummyFace(bbox=(50, 50, 250, 250))
        self.client = TestClient(main.app)
        self.engine = Mock()
        self.engine.det_size = (640, 640)
        engine = main.FaceEngine()
        self.engine.MODEL_ID = engine.MODEL_ID
        self.engine.PREPROCESSING_VERSION = engine.PREPROCESSING_VERSION
        self.engine.DIMENSION = engine.DIMENSION
        self.engine.analyze.return_value = [self.face]
        self.engine.attendance_artifacts.return_value = {"detection": "d" * 64, "recognition": "a" * 64}
        self.engine.get_model_version.return_value = "a" * 64
        with patch.object(engine, "get_model_version", return_value="a" * 64):
            result = engine.evaluate_enrollment_quality(create_test_image(), self.face)
        self.engine.evaluate_enrollment_quality.return_value = result
        self.pad = Mock(profile_sha="c" * 64, config={"threshold": 0.75})
        self.pad.evaluate.return_value = (0.75, True)

    def request(self, key="test-key"):
        return self.client.post("/attendance/infer", headers={"X-Internal-Service-Key": key},
                                files={"file": ("test.png", self.frame, "image/png")})

    def test_auth_and_missing_artifact_fail_closed_before_face_analysis(self):
        with (patch.object(main, "engine", self.engine),
              patch.dict(os.environ, {"FACE_SERVICE_SECRET": ""}, clear=True)):
            self.assertEqual(self.request().status_code, 503)
        with (patch.object(main, "engine", self.engine),
              patch.dict(os.environ, {"FACE_SERVICE_SECRET": "test-key"}, clear=True)):
            self.assertEqual(self.request("invalid").status_code, 401)
            self.assertEqual(self.request().status_code, 503)
        self.engine.analyze.assert_not_called()

    def test_same_frame_quality_embedding_and_pad_with_effective_policy_pin(self):
        with (patch.object(main, "engine", self.engine), patch.object(main, "configured_pad", return_value=self.pad),
              patch.dict(os.environ, {"FACE_SERVICE_SECRET": "test-key"}, clear=True)):
            first = self.request()
            self.assertEqual(first.status_code, 200, first.text)
            result = first.json()
            self.assertEqual(result["frameSha256"], hashlib.sha256(self.frame).hexdigest())
            self.assertEqual(result["livenessScore"], 0.75)
            self.assertEqual(len(result["embedding"]), 512)
            image = self.engine.analyze.call_args.args[0]
            self.assertIs(image, self.engine.evaluate_enrollment_quality.call_args.args[0])
            self.assertIs(image, self.pad.evaluate.call_args.args[0])
            with patch.dict(os.environ, {"MIN_FACE_WIDTH": "140"}):
                changed = self.request().json()
            self.assertNotEqual(result["policyFingerprint"], changed["policyFingerprint"])

    def test_rejection_does_not_return_embedding_and_nan_is_unavailable(self):
        with (patch.object(main, "engine", self.engine), patch.object(main, "configured_pad", return_value=self.pad),
              patch.dict(os.environ, {"FACE_SERVICE_SECRET": "test-key"}, clear=True)):
            self.pad.evaluate.return_value = (0.75, False)
            rejected = self.request()
            self.assertEqual(rejected.status_code, 422)
            self.assertEqual(rejected.json(), {"detail": "LIVENESS_REJECTED"})
            self.pad.evaluate.return_value = (float("nan"), True)
            self.assertEqual(self.request().status_code, 503)
            self.engine.analyze.return_value = [self.face, self.face]
            self.assertEqual(self.request().json(), {"detail": "MULTIPLE_FACES"})


class TestPadArtifact(unittest.TestCase):
    CONFIG = {"schema": 1, "artifactSha256": digest(b"synthetic"), "input": "pixels", "output": "scores",
              "width": 2, "height": 2, "layout": "NCHW", "color": "RGB", "region": "clipped-face-box",
              "interpolation": "nearest", "scale": 1, "mean": [0, 0, 0], "std": [1, 1, 1],
              "outputKind": "softmax-logits", "classes": 2, "liveIndex": 1, "threshold": 0.6}

    def test_pinned_bytes_and_explicit_tensor_and_score_contract(self):
        session = Mock()
        session.get_inputs.return_value = [SimpleNamespace(name="pixels", type="tensor(float)", shape=[1, 3, 2, 2])]
        session.get_outputs.return_value = [SimpleNamespace(name="scores", type="tensor(float)", shape=[1, 2])]
        session.run.return_value = [np.array([[0, 1]], dtype=np.float32)]
        factory = Mock(return_value=session)
        with tempfile.TemporaryDirectory() as directory:
            profile = Path(directory) / "profile.json"
            artifact = Path(directory) / "pad.onnx"
            raw = json.dumps(self.CONFIG).encode()
            profile.write_bytes(raw)
            artifact.write_bytes(b"unverified")
            with patch.dict("sys.modules", {"onnxruntime": SimpleNamespace(InferenceSession=factory)}):
                with self.assertRaises(PadUnavailable):
                    load_pad(str(profile), digest(raw), str(artifact))
                artifact.write_bytes(b"synthetic")
                with self.assertRaises(PadUnavailable):
                    load_pad(str(profile), "b" * 64, str(artifact))
                factory.assert_not_called()
                pad = load_pad(str(profile), digest(raw), str(artifact))
                factory.assert_called_once_with(b"synthetic", providers=["CPUExecutionProvider"])

        img = np.zeros((3, 3, 3), dtype=np.uint8)
        img[1:, 1:] = [1, 2, 3]
        self.assertAlmostEqual(pad.score(img, [1, 1, 3, 3]), 0.73105858)
        tensor = session.run.call_args.args[1]["pixels"]
        self.assertEqual(tensor.shape, (1, 3, 2, 2))
        self.assertEqual(tensor[0, :, 0, 0].tolist(), [3, 2, 1])
        session.run.return_value = [np.array([[0, np.inf]])]
        with self.assertRaises(PadUnavailable):
            pad.score(img, [1, 1, 3, 3])

    def test_missing_preprocessing_is_not_defaulted(self):
        config = self.CONFIG.copy()
        config.pop("color")
        factory = Mock()
        with self.assertRaises(PadUnavailable):
            PadModel(config, "a" * 64, b"synthetic", factory)
        factory.assert_not_called()

    MINIFAS = dict(CONFIG, schema=2, region="minifas-2.7-shift-inward", decision="argmax-and-threshold",
                   width=80, height=80, color="BGR", interpolation="linear", classes=3,
                   outputKind="probability", threshold=0.5)

    def test_minifas_profile_requires_explicit_crop_preprocessing_and_decision(self):
        factory = Mock()
        for changes in ({"schema": 1}, {"region": "full-frame"}, {"decision": "threshold"},
                        {"outputKind": "softmax-logits"}, {"liveIndex": 0}, {"scale": 1 / 255}):
            with self.subTest(changes=changes), self.assertRaises(PadUnavailable):
                PadModel(dict(self.MINIFAS, **changes), "a" * 64, b"synthetic", factory)
        factory.assert_not_called()
        def pin(config):
            return fingerprint(digest(json.dumps(config).encode()), {}, {}, [])

        self.assertNotEqual(pin(self.MINIFAS), pin(dict(self.MINIFAS, artifactSha256="b" * 64)))
        self.assertNotEqual(pin(self.MINIFAS), pin(dict(self.MINIFAS, region="full-frame")))

    def test_minifas_crop_and_raw_bgr_tensor(self):
        shape = (320, 240, 3)
        self.assertEqual(minifas_crop_bounds(shape, (0, 100, 39.5, 139.5)), (0, 66, 109, 175))
        self.assertEqual(minifas_crop_bounds(shape, (210.2, 285.1, 239.3, 317.6)), (158, 229, 240, 320))
        self.assertEqual(minifas_crop_bounds(shape, (0, 0, 240, 320)), (0, 0, 240, 320))
        for bbox in ((-1, 2, 30, 32), (5, 5, 4, 20), (0, 0, float("nan"), 20)):
            with self.subTest(bbox=bbox), self.assertRaises(PadUnavailable):
                minifas_crop_bounds(shape, bbox)

        import cv2

        y, x = np.indices(shape[:2])
        image = np.stack((x, y % 256, (x + y) % 256), axis=2).astype(np.uint8)
        pad, session = self.minifas_model()
        session.run.return_value = [np.array([[0.1, 0.8, 0.1]], dtype=np.float32)]
        pad.evaluate(image, (0, 100, 39.5, 139.5))
        expected = cv2.resize(image[66:175, :109], (80, 80)).transpose(2, 0, 1)[None].astype(np.float32)
        np.testing.assert_array_equal(session.run.call_args.args[1]["pixels"], expected)

    def test_minifas_argmax_tie_floor_and_invalid_probabilities(self):
        pad, session = self.minifas_model()
        image = np.zeros((32, 32, 3), dtype=np.uint8)
        for values, accepted in (([0.5, 0.5, 0], False), ([0, 0.5, 0.5], True),
                                 ([0.3, 0.45, 0.25], False), ([0.1, 0.8, 0.1], True)):
            with self.subTest(values=values):
                session.run.return_value = [np.array([values], dtype=np.float32)]
                score, decision = pad.evaluate(image, (1, 1, 20, 20))
                self.assertAlmostEqual(score, values[1])
                self.assertEqual(decision, accepted)
        for values in ([0.1, 0.8, 0.2], [0, 1.1, -0.1], [0, float("nan"), 1]):
            with self.subTest(values=values), self.assertRaises(PadUnavailable):
                session.run.return_value = [np.array([values], dtype=np.float32)]
                pad.evaluate(image, (1, 1, 20, 20))

    def minifas_model(self):
        session = Mock()
        session.get_inputs.return_value = [SimpleNamespace(name="pixels", type="tensor(float)", shape=[1, 3, 80, 80])]
        session.get_outputs.return_value = [SimpleNamespace(name="scores", type="tensor(float)", shape=[1, 3])]
        return PadModel(self.MINIFAS, "a" * 64, b"synthetic", Mock(return_value=session)), session