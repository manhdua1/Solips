package com.pandora.coreservice.service;

import com.pandora.coreservice.repo.StoredFaceSample;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
public class FaceEmbeddingCipher {

    static final String ACTIVE_KEY_ENV = "FACE_EMBEDDING_ACTIVE_KEY_ID";
    static final String KEYRING_ENV = "FACE_EMBEDDING_KEYS";
    static final int DIMENSION = 512;
    static final int EMBEDDING_BYTES = DIMENSION * Float.BYTES;
    private static final int MAGIC = 0x53464542; // SFEB
    private static final byte VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final int FIXED_HEADER_BYTES = Integer.BYTES + 2 + NONCE_BYTES;
    private static final Pattern KEY_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final String activeKeyId;
    private final Map<String, SecretKey> keys;
    private final SecureRandom random = new SecureRandom();

    public FaceEmbeddingCipher() {
        this(System.getenv(ACTIVE_KEY_ENV), System.getenv(KEYRING_ENV));
    }

    FaceEmbeddingCipher(String activeKeyId, String keyring) {
        if (activeKeyId == null && keyring == null) {
            this.activeKeyId = null;
            this.keys = Map.of();
            return;
        }
        if (activeKeyId == null || !KEY_ID.matcher(activeKeyId).matches() || keyring == null) {
            throw new StorageException("Invalid face embedding key configuration");
        }
        Map<String, SecretKey> loaded = new HashMap<>();
        for (String entry : keyring.split(",", -1)) {
            String[] parts = entry.split(":", 2);
            if (parts.length != 2 || !KEY_ID.matcher(parts[0]).matches() || loaded.containsKey(parts[0])) {
                throw new StorageException("Invalid face embedding key configuration");
            }
            byte[] raw;
            try {
                raw = Base64.getDecoder().decode(parts[1]);
            } catch (IllegalArgumentException ex) {
                throw new StorageException("Invalid face embedding key configuration");
            }
            try {
                if (raw.length != 32) {
                    throw new StorageException("Invalid face embedding key configuration");
                }
                loaded.put(parts[0], new SecretKeySpec(raw, "AES"));
            } finally {
                Arrays.fill(raw, (byte) 0);
            }
        }
        if (!loaded.containsKey(activeKeyId)) {
            throw new StorageException("Invalid face embedding key configuration");
        }
        this.activeKeyId = activeKeyId;
        this.keys = Map.copyOf(loaded);
    }

    boolean isConfigured() {
        return activeKeyId != null;
    }

    void requireConfigured() {
        if (!isConfigured()) {
            throw new StorageException("Face embedding keys are not configured");
        }
    }

    byte[] seal(StoredFaceSample sample, byte[] plaintext) {
        requireConfigured();
        if (plaintext == null || plaintext.length != EMBEDDING_BYTES) {
            throw new StorageException("Invalid face embedding plaintext length");
        }
        byte[] id = activeKeyId.getBytes(StandardCharsets.US_ASCII);
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] header = ByteBuffer.allocate(FIXED_HEADER_BYTES + id.length)
                .putInt(MAGIC).put(VERSION).put((byte) id.length).put(id).put(nonce).array();
        byte[] ciphertext = crypt(Cipher.ENCRYPT_MODE, keys.get(activeKeyId), nonce, header, sample, plaintext);
        return ByteBuffer.allocate(header.length + ciphertext.length).put(header).put(ciphertext).array();
    }

    byte[] open(StoredFaceSample sample) {
        requireConfigured();
        byte[] blob = sample.embedding();
        if (!hasEnvelopeMarker(blob) || blob.length < FIXED_HEADER_BYTES + 1 + EMBEDDING_BYTES + TAG_BYTES) {
            throw new StorageException("Face embedding is not a supported encrypted envelope");
        }
        ByteBuffer in = ByteBuffer.wrap(blob);
        in.position(Integer.BYTES);
        byte version = in.get();
        int keyLength = Byte.toUnsignedInt(in.get());
        int headerLength = FIXED_HEADER_BYTES + keyLength;
        if (version != VERSION || keyLength < 1 || keyLength > 64
                || blob.length != headerLength + EMBEDDING_BYTES + TAG_BYTES) {
            throw new StorageException("Face embedding is not a supported encrypted envelope");
        }
        String keyId = new String(blob, in.position(), keyLength, StandardCharsets.US_ASCII);
        SecretKey key = keys.get(keyId);
        if (key == null) {
            throw new StorageException("Face embedding decryption key is unavailable");
        }
        in.position(in.position() + keyLength);
        byte[] nonce = new byte[NONCE_BYTES];
        in.get(nonce);
        return crypt(Cipher.DECRYPT_MODE, key, nonce, Arrays.copyOf(blob, headerLength), sample,
                Arrays.copyOfRange(blob, headerLength, blob.length));
    }

    boolean usesActiveKey(byte[] authenticatedBlob) {
        byte[] id = activeKeyId.getBytes(StandardCharsets.US_ASCII);
        int offset = Integer.BYTES + 2;
        return Byte.toUnsignedInt(authenticatedBlob[offset - 1]) == id.length
                && Arrays.equals(id, 0, id.length, authenticatedBlob, offset, offset + id.length);
    }

    static boolean hasEnvelopeMarker(byte[] blob) {
        return blob != null && blob.length >= Integer.BYTES && ByteBuffer.wrap(blob).getInt() == MAGIC;
    }

    private static byte[] crypt(int mode, SecretKey key, byte[] nonce, byte[] header,
                                StoredFaceSample sample, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * Byte.SIZE, nonce));
            cipher.updateAAD(header);
            cipher.updateAAD(identity(sample));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException ex) {
            throw new StorageException("Face embedding cryptographic operation failed");
        }
    }

    static byte[] identity(StoredFaceSample sample) {
        if (sample.id() == null || sample.enrollmentId() == null || sample.employeeId() == null
                || sample.slot() < 0 || sample.slot() >= 3 || sample.dimension() != DIMENSION) {
            throw new StorageException("Invalid face embedding identity metadata");
        }
        byte[] model = metadataBytes(sample.modelId(), 64);
        byte[] version = metadataBytes(sample.modelVersion(), 128);
        byte[] preprocessing = metadataBytes(sample.preprocessingVersion(), 64);
        ByteBuffer output = ByteBuffer.allocate(6 * Long.BYTES + 5 * Integer.BYTES
                + model.length + version.length + preprocessing.length);
        putUuid(output, sample.id());
        putUuid(output, sample.enrollmentId());
        putUuid(output, sample.employeeId());
        output.putInt(sample.slot()).putInt(sample.dimension());
        for (byte[] part : new byte[][]{model, version, preprocessing}) {
            output.putInt(part.length).put(part);
        }
        return output.array();
    }

    private static byte[] metadataBytes(String value, int maxChars) {
        if (value == null || value.isBlank() || value.length() > maxChars
                || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new StorageException("Invalid face embedding model metadata");
        }
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static void putUuid(ByteBuffer output, UUID id) {
        output.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
    }

    static final class StorageException extends RuntimeException {
        StorageException(String message) {
            super(message);
        }
    }
}
