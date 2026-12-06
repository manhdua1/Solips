package com.pandora.coreservice.service;

import com.pandora.coreservice.config.FaceProperties;
import com.pandora.coreservice.repo.StoredFaceSample;
import com.pandora.coreservice.dto.FaceEmbeddingResult;
import com.pandora.coreservice.dto.KioskRecognitionResult;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.EmployeeFaceSampleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class KioskRecognitionService {

    private final FaceServiceClient faceServiceClient;
    private final EmployeeFaceSampleRepository employeeFaceSampleRepository;
    private final FaceProperties faceProperties;
    private final FaceEmbeddingCipher faceEmbeddingCipher;

    public KioskRecognitionResult recognize(MultipartFile image) {
        FaceEmbeddingResult probeResult;
        try {
            probeResult = faceServiceClient.embedEnrollmentImage(image);
        } catch (AppException e) {
            ErrorCode code = e.getErrorCode();
            if (code == ErrorCode.NO_FACE
                    || code == ErrorCode.MULTIPLE_FACES
                    || code == ErrorCode.FACE_TOO_SMALL
                    || code == ErrorCode.IMAGE_BLURRY
                    || code == ErrorCode.ILLUMINATION_POOR) {
                return new KioskRecognitionResult(false, code.name());
            }
            throw e;
        }

        return matchCandidateSamples(probeResult);
    }

    @Transactional(readOnly = true)
    public KioskRecognitionResult matchCandidateSamples(FaceEmbeddingResult probeResult) {
        Match match = match(probeResult);
        return new KioskRecognitionResult(match.employeeId() != null, match.reason());
    }

    record Match(UUID employeeId, double score, String reason) {}

    @Transactional(readOnly = true)
    public Match match(FaceEmbeddingResult probeResult) {
        try {
            return matchEncryptedSamples(probeResult);
        } catch (FaceEmbeddingCipher.StorageException ex) {
            throw new AppException(ErrorCode.FACE_SERVICE_UNAVAILABLE);
        }
    }

    private Match matchEncryptedSamples(FaceEmbeddingResult probeResult) {
        faceEmbeddingCipher.requireConfigured();
        List<StoredFaceSample> candidates = employeeFaceSampleRepository.findActiveCandidateSamples();
        if (candidates == null || candidates.isEmpty()) {
            return new Match(null, 0, "NO_ENROLLED_SAMPLES");
        }

        int liveDim = probeResult.getDimension();
        String liveModelId = probeResult.getModelId();
        String liveModelVersion = probeResult.getModelVersion();
        String livePrepVersion = probeResult.getPreprocessingVersion();
        List<Float> probeEmbedding = probeResult.getEmbedding();

        if (probeEmbedding == null || probeEmbedding.size() != liveDim) {
            throw new AppException(ErrorCode.UPSTREAM_FACE_SERVICE_ERROR);
        }

        Map<UUID, Double> employeeScores = new HashMap<>();

        for (StoredFaceSample candidate : candidates) {
            // Authenticate metadata even on incompatible samples before relying on it.
            byte[] bytes = faceEmbeddingCipher.open(candidate);
            try {
                if (candidate.dimension() != liveDim
                        || (liveModelId != null && !liveModelId.equalsIgnoreCase(candidate.modelId()))
                        || (liveModelVersion != null && !liveModelVersion.equalsIgnoreCase(candidate.modelVersion()))
                        || (livePrepVersion != null && !livePrepVersion.equalsIgnoreCase(candidate.preprocessingVersion()))) {
                    continue;
                }
                double sim = scoreCandidate(probeEmbedding, bytes);
                if (Double.isFinite(sim)) {
                    employeeScores.merge(candidate.employeeId(), sim, Math::max);
                }
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }

        if (employeeScores.isEmpty()) {
            return new Match(null, 0, "NO_ENROLLED_SAMPLES");
        }

        var rankedScores = employeeScores.entrySet().stream()
            .sorted(Map.Entry.<UUID, Double>comparingByValue().reversed())
                .toList();

        double minScore = 0.50;
        double minMargin = 0.08;
        if (faceProperties != null && faceProperties.getRecognition() != null) {
            minScore = faceProperties.getRecognition().getMinScore();
            minMargin = faceProperties.getRecognition().getMinMargin();
        }
        if (!Double.isFinite(minScore) || minScore <= 0 || minScore > 1
                || !Double.isFinite(minMargin) || minMargin <= 0 || minMargin > 2) {
            throw new AppException(ErrorCode.FACE_SERVICE_UNAVAILABLE);
        }

        double top1 = rankedScores.getFirst().getValue();
        double epsilon = 1e-6;

        if (top1 < (minScore - epsilon)) {
            return new Match(null, 0, "UNKNOWN");
        }
        if (rankedScores.size() > 1 && top1 - rankedScores.get(1).getValue() < (minMargin - epsilon)) {
            return new Match(null, 0, "AMBIGUOUS");
        }

        return new Match(rankedScores.getFirst().getKey(), top1, "MATCHED");
    }

    private static double scoreCandidate(List<Float> probeEmbedding, byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] vector = new float[probeEmbedding.size()];
        boolean allZero = true;
        try {
            for (int i = 0; i < vector.length; i++) {
                float value = buffer.getFloat();
                if (!Float.isFinite(value)) {
                    return Double.NaN;
                }
                allZero &= value == 0.0f;
                vector[i] = value;
            }
            return allZero ? Double.NaN : computeCosineSimilarity(probeEmbedding, vector);
        } finally {
            Arrays.fill(vector, 0.0f);
        }
    }

    public static double computeCosineSimilarity(List<Float> u, float[] v) {
        if (u == null || v == null || u.size() != v.length) {
            return -1.0;
        }
        double dot = 0.0;
        double normU = 0.0;
        double normV = 0.0;

        for (int i = 0; i < v.length; i++) {
            Float valU = u.get(i);
            if (valU == null || !Float.isFinite(valU)) {
                return -1.0;
            }
            double du = valU.doubleValue();
            double dv = v[i];
            dot += du * dv;
            normU += du * du;
            normV += dv * dv;
        }

        if (normU <= 0.0 || normV <= 0.0 || !Double.isFinite(dot) || !Double.isFinite(normU) || !Double.isFinite(normV)) {
            return -1.0;
        }

        return dot / (Math.sqrt(normU) * Math.sqrt(normV));
    }
}
