# main.py
import asyncio
import math
import os
import secrets
from threading import Lock
from types import MappingProxyType

import cv2
import numpy as np
from fastapi import FastAPI, File, HTTPException, Request, UploadFile
from fastapi.responses import JSONResponse
from starlette.concurrency import run_in_threadpool

from config import load_environment

# Load optional .env configuration before importing engine or reading environment variables
load_environment()

from face_engine import FaceEngine, QualityCheckError
from attendance_pad import PadUnavailable, configured_pad, digest, fingerprint

MAX_IMAGE_BYTES = int(os.getenv("MAX_IMAGE_BYTES", str(2 * 1024 * 1024)))  # 2 MiB per image default
MAX_REQUEST_BYTES = int(os.getenv("MAX_REQUEST_BYTES", str(7 * 1024 * 1024)))
MAX_SIDE = int(os.getenv("MAX_IMAGE_SIDE", "4096"))
MAX_PIXELS = int(os.getenv("MAX_IMAGE_PIXELS", "8000000"))
ALLOWED_CONTENT_TYPES = {"image/jpeg", "image/png", "image/webp", "image/jpg"}

app = FastAPI(title="Solips Face Service")
engine = FaceEngine(lazy_load=os.getenv("FACE_ENGINE_LAZY", "true").lower() in ("true", "1"))

CONCURRENCY_LIMIT = int(os.getenv("FACE_CONCURRENCY_LIMIT", "4"))
inference_semaphore = asyncio.Semaphore(CONCURRENCY_LIMIT)


@app.middleware("http")
async def limit_request_size(request: Request, call_next):
    content_length = request.headers.get("content-length")
    if content_length:
        try:
            if int(content_length) > MAX_REQUEST_BYTES:
                return JSONResponse(
                    status_code=413,
                    content={
                        "detail": f"UPLOAD_LIMITS_EXCEEDED: Request payload exceeds maximum {MAX_REQUEST_BYTES} bytes limit"
                    },
                )
        except (ValueError, TypeError):
            pass
    return await call_next(request)


def verify_auth(request: Request, require_secret: bool = False):
    secret = os.getenv("FACE_SERVICE_SECRET", "").strip()
    if not secret:
        if require_secret:
            raise HTTPException(status_code=503, detail="CONFIG_UNAVAILABLE")
        # If no secret is configured, allow internal calls (e.g. dev/test)
        return

    # Check X-Internal-Service-Key header or Bearer authorization
    provided_key = request.headers.get("X-Internal-Service-Key")
    if not provided_key:
        auth_header = request.headers.get("Authorization", "")
        if auth_header.startswith("Bearer "):
            provided_key = auth_header[7:].strip()

    if not provided_key or not secrets.compare_digest(provided_key, secret):
        raise HTTPException(status_code=401, detail="UNAUTHORIZED")


async def read_and_validate_image(file: UploadFile, *, include_digest=False):
    raw_content_type = (file.content_type or "").lower().strip()
    content_type = raw_content_type.split(";")[0].strip()
    if content_type not in ALLOWED_CONTENT_TYPES:
        raise HTTPException(
            status_code=415,
            detail=f"UNSUPPORTED_MEDIA_TYPE: Expected one of {sorted(ALLOWED_CONTENT_TYPES)}, got {raw_content_type}",
        )

    chunk_size = 64 * 1024
    buffer = bytearray()

    while True:
        chunk = await file.read(chunk_size)
        if not chunk:
            break
        buffer.extend(chunk)
        if len(buffer) > MAX_IMAGE_BYTES:
            raise HTTPException(
                status_code=413,
                detail=f"UPLOAD_LIMITS_EXCEEDED: Image size exceeds {MAX_IMAGE_BYTES} bytes limit",
            )

    if len(buffer) == 0:
        raise HTTPException(status_code=415, detail="UNSUPPORTED_MEDIA_TYPE: Empty file")

    img = cv2.imdecode(np.frombuffer(buffer, np.uint8), cv2.IMREAD_COLOR)
    if img is None:
        raise HTTPException(status_code=415, detail="UNSUPPORTED_MEDIA_TYPE: Unable to decode image")

    h, w = img.shape[:2]
    if w > MAX_SIDE or h > MAX_SIDE or (w * h) > MAX_PIXELS:
        raise HTTPException(
            status_code=413,
            detail=f"UPLOAD_LIMITS_EXCEEDED: Dimensions {w}x{h} ({w*h} pixels) exceed maximum side {MAX_SIDE} or pixel limit {MAX_PIXELS}",
        )

    return (img, digest(buffer)) if include_digest else img


@app.get("/health")
def health():
    return {"status": "ok"}


@app.post("/detect")
async def detect(request: Request, file: UploadFile = File(...)):
    verify_auth(request)
    img = await read_and_validate_image(file)
    async with inference_semaphore:
        faces = engine.analyze(img)
    return {
        "count": len(faces),
        "faces": [
            {
                "bbox": f.bbox.tolist() if hasattr(f.bbox, "tolist") else list(f.bbox),
                "score": float(f.det_score) if hasattr(f, "det_score") else 1.0,
            }
            for f in faces
        ],
    }


@app.post("/embed")
async def embed(request: Request, file: UploadFile = File(...)):
    verify_auth(request)
    img = await read_and_validate_image(file)
    async with inference_semaphore:
        faces = engine.analyze(img)
    if not faces:
        raise HTTPException(status_code=422, detail="NO_FACE")
    if len(faces) > 1:
        raise HTTPException(status_code=422, detail="MULTIPLE_FACES")
    f = faces[0]

    raw_emb = getattr(f, "normed_embedding", None)
    if raw_emb is None:
        raw_emb = getattr(f, "embedding", None)
    if raw_emb is None:
        raise HTTPException(status_code=422, detail="Face object missing embedding")

    bbox_val = f.bbox.tolist() if hasattr(f.bbox, "tolist") else list(f.bbox)
    emb_val = raw_emb.tolist() if hasattr(raw_emb, "tolist") else list(raw_emb)

    return {
        "embedding": emb_val,
        "det_score": float(f.det_score) if hasattr(f, "det_score") else 1.0,
        "bbox": bbox_val,
    }


@app.post("/enrollment/embed")
async def enrollment_embed(request: Request, file: UploadFile = File(...)):
    verify_auth(request, require_secret=True)
    img = await read_and_validate_image(file)

    async with inference_semaphore:
        faces = engine.analyze(img)

    if not faces:
        raise HTTPException(status_code=422, detail="NO_FACE")
    if len(faces) > 1:
        raise HTTPException(status_code=422, detail="MULTIPLE_FACES")

    try:
        result = engine.evaluate_enrollment_quality(img, faces[0])
        return JSONResponse(status_code=200, content=result)
    except QualityCheckError as e:
        raise HTTPException(status_code=422, detail=e.code)
    except ValueError as e:
        raise HTTPException(status_code=422, detail=str(e))


@app.post("/enrollment/quality")
async def enrollment_quality(request: Request, file: UploadFile = File(...)):
    verify_auth(request, require_secret=True)
    img = await read_and_validate_image(file)

    async with inference_semaphore:
        faces = engine.detect(img)

    if not faces:
        raise HTTPException(status_code=422, detail="NO_FACE")
    if len(faces) > 1:
        raise HTTPException(status_code=422, detail="MULTIPLE_FACES")

    try:
        result = engine.evaluate_quality(img, faces[0])
        return JSONResponse(status_code=200, content=result)
    except QualityCheckError as e:
        raise HTTPException(status_code=422, detail=e.code)
    except ValueError as e:
        raise HTTPException(status_code=422, detail=str(e))


_attendance_policy = None
_attendance_policy_lock = Lock()


def _validate_attendance_policy():
    quality = dict(FaceEngine.quality_policy())
    if (not all(map(math.isfinite, quality.values()))
            or quality["min_width"] <= 0 or quality["min_height"] <= 0
            or not 0 < quality["min_area_ratio"] <= 1 or quality["min_laplacian_var"] <= 0
            or not 0 <= quality["min_brightness"] < quality["max_brightness"] <= 255):
        raise PadUnavailable()
    pad = configured_pad()
    artifacts = engine.attendance_artifacts()
    if engine.get_model_version() != artifacts["recognition"]:
        raise PadUnavailable()
    policy = fingerprint(pad.profile_sha, quality,
                         {"id": engine.MODEL_ID, "preprocessing": engine.PREPROCESSING_VERSION,
                          "dimension": engine.DIMENSION, "detectionSize": engine.det_size, **artifacts},
                         [MAX_IMAGE_BYTES, MAX_SIDE, MAX_PIXELS, MAX_REQUEST_BYTES])
    return pad, MappingProxyType(quality), policy


def attendance_policy():
    """Use the first fully validated policy until restart; failed loads are retried."""
    global _attendance_policy
    with _attendance_policy_lock:
        if _attendance_policy is None:
            _attendance_policy = _validate_attendance_policy()
        return _attendance_policy


def attendance_inference(img, frame_sha):
    pad, quality, policy = attendance_policy()
    faces = engine.analyze(img)
    if len(faces) != 1:
        raise QualityCheckError("NO_FACE" if not faces else "MULTIPLE_FACES")
    face = faces[0]
    x1, y1, x2, y2 = map(float, face.bbox)
    h, w = img.shape[:2]
    if not (0 <= x1 < x2 <= w and 0 <= y1 < y2 <= h):
        raise QualityCheckError("FACE_TOO_SMALL")
    result = engine.evaluate_enrollment_quality(img, face, quality)
    if len(result["embedding"]) != engine.DIMENSION or not all(map(math.isfinite, result["embedding"])):
        raise PadUnavailable()
    score, accepted = pad.evaluate(img, face.bbox)
    if not math.isfinite(score) or not 0 <= score <= 1:
        raise PadUnavailable()
    if not accepted:
        raise QualityCheckError("LIVENESS_REJECTED")
    result.update(frameSha256=frame_sha, livenessScore=score, policyFingerprint=policy)
    return result


@app.post("/attendance/infer")
async def infer_attendance(request: Request, file: UploadFile = File(...)):
    verify_auth(request, require_secret=True)
    img, frame_sha = await read_and_validate_image(file, include_digest=True)
    try:
        async with inference_semaphore:
            return await run_in_threadpool(attendance_inference, img, frame_sha)
    except QualityCheckError as exc:
        raise HTTPException(status_code=422, detail=exc.code) from None
    except Exception:
        raise HTTPException(status_code=503, detail="ATTENDANCE_INFERENCE_UNAVAILABLE") from None


if __name__ == "__main__":
    import uvicorn

    host = os.getenv("FACE_SERVICE_HOST", "127.0.0.1")
    port = int(os.getenv("FACE_SERVICE_PORT", "8001"))
    uvicorn.run("main:app", host=host, port=port, reload=False)
