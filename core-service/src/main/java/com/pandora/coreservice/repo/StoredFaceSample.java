package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.EmployeeFaceSample;

import java.util.UUID;

public record StoredFaceSample(UUID id, UUID enrollmentId, UUID employeeId, int slot, byte[] embedding,
                               int dimension, String modelId, String modelVersion, String preprocessingVersion) {
    public static StoredFaceSample from(EmployeeFaceSample sample) {
        var enrollment = sample.getEnrollment();
        return new StoredFaceSample(sample.getId(), enrollment.getId(), enrollment.getEmployeeId(), sample.getSlot(),
                sample.getEmbedding(), sample.getDimension(), sample.getModelId(), sample.getModelVersion(),
                sample.getPreprocessingVersion());
    }
}
