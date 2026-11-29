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
from attendance_pad import PadModel, PadUnavailable, digest, load_pad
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
        self.pad.score.return_value = 0.75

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
            self.assertIs(image, self.pad.score.call_args.args[0])
            with patch.dict(os.environ, {"MIN_FACE_WIDTH": "140"}):
                changed = self.request().json()
            self.assertNotEqual(result["policyFingerprint"], changed["policyFingerprint"])

    def test_rejection_does_not_return_embedding_and_nan_is_unavailable(self):
        with (patch.object(main, "engine", self.engine), patch.object(main, "configured_pad", return_value=self.pad),
              patch.dict(os.environ, {"FACE_SERVICE_SECRET": "test-key"}, clear=True)):
            self.pad.score.return_value = 0.74
            rejected = self.request()
            self.assertEqual(rejected.status_code, 422)
            self.assertEqual(rejected.json(), {"detail": "LIVENESS_REJECTED"})
            self.pad.score.return_value = float("nan")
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