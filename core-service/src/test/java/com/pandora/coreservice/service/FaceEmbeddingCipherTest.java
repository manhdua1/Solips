package com.pandora.coreservice.service;

import com.pandora.coreservice.repo.StoredFaceSample;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FaceEmbeddingCipherTest {

    static final String OLD = "old:" + testKey((byte) 1);
    static final String NEW = "new:" + testKey((byte) 2);

    static FaceEmbeddingCipher cipher() {
        return new FaceEmbeddingCipher("old", OLD);
    }

    static byte[] vector() {
        return ByteBuffer.allocate(FaceEmbeddingCipher.EMBEDDING_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(0.6f).putFloat(-0.8f).array();
    }

    static StoredFaceSample sample(byte[] blob) {
        return new StoredFaceSample(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, blob,
                512, "buffalo_l", "hash1", "prep1");
    }

    static StoredFaceSample withBlob(StoredFaceSample s, byte[] blob) {
        return new StoredFaceSample(s.id(), s.enrollmentId(), s.employeeId(), s.slot(), blob,
                s.dimension(), s.modelId(), s.modelVersion(), s.preprocessingVersion());
    }

    @Test
    void roundTripsExactlyAndUsesAFreshNonce() {
        var cipher = cipher();
        byte[] plaintext = vector();
        var s = sample(null);
        byte[] first = cipher.seal(s, plaintext);
        byte[] second = cipher.seal(s, plaintext);
        int nonceOffset = 4 + 1 + 1 + "old".length();

        assertThat(Arrays.copyOfRange(first, nonceOffset, nonceOffset + 12))
                .isNotEqualTo(Arrays.copyOfRange(second, nonceOffset, nonceOffset + 12));
        assertThat(cipher.open(withBlob(s, first))).containsExactly(plaintext);
        assertThat(cipher.open(withBlob(s, second))).containsExactly(plaintext);
    }

    @Test
    void authenticatesHeaderCiphertextAndRowIdentity() {
        var cipher = cipher();
        var s = sample(null);
        byte[] blob = cipher.seal(s, vector());
        for (int index : new int[]{0, 4, 6, 9, 22, blob.length - 1}) {
            byte[] damaged = blob.clone();
            damaged[index] ^= 1;
            assertThatThrownBy(() -> cipher.open(withBlob(s, damaged)))
                    .isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        }
        for (StoredFaceSample changed : new StoredFaceSample[]{sample(blob),
                new StoredFaceSample(s.id(), s.enrollmentId(), s.employeeId(), 2, blob, 512,
                        s.modelId(), s.modelVersion(), s.preprocessingVersion()),
                new StoredFaceSample(s.id(), s.enrollmentId(), s.employeeId(), s.slot(), blob, 512,
                        s.modelId(), "hash2", s.preprocessingVersion())}) {
            assertThatThrownBy(() -> cipher.open(changed)).isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        }
    }

    @Test
    void rotationReadsHistoricalKeysButMissingOrWrongKeysNeverDecrypt() {
        var previous = cipher();
        var current = new FaceEmbeddingCipher("new", OLD + "," + NEW);
        var s = sample(null);
        var older = withBlob(s, previous.seal(s, vector()));
        var newer = withBlob(s, current.seal(s, vector()));
        assertThat(current.open(older)).containsExactly(vector());
        assertThat(current.open(newer)).containsExactly(vector());
        assertThatThrownBy(() -> previous.open(newer)).isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        var wrongKey = new FaceEmbeddingCipher("old", "old:" + testKey((byte) 3));
        assertThatThrownBy(() -> wrongKey.open(older)).isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        var unconfigured = new FaceEmbeddingCipher(null, null);
        assertThatThrownBy(() -> unconfigured.open(older)).isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        assertThatThrownBy(() -> unconfigured.seal(s, vector())).isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        assertThatThrownBy(() -> new FaceEmbeddingCipher("new", OLD)).isInstanceOf(FaceEmbeddingCipher.StorageException.class);
    }

    private static String testKey(byte value) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, value);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
