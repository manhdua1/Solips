package com.pandora.coreservice.service;

import com.pandora.coreservice.repo.StoredFaceSample;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Standalone operator tool; never runs in the application lifecycle. */
public final class FaceEmbeddingOfflineMigration {

    private static final int PAGE_SIZE = 250;
    private static final String SCAN = """
            SELECT s.id, s.enrollment_id, e.employee_id, s.slot, s.embedding, s.dimension,
                   s.model_id, s.model_version, s.preprocessing_version
            FROM employee_face_samples s LEFT JOIN employee_face_enrollments e ON e.id = s.enrollment_id
            """;
    private static final String REPLACE = "UPDATE employee_face_samples SET embedding = ? WHERE id = ? AND embedding = ?";

    private FaceEmbeddingOfflineMigration() {
    }

    enum Mode { PREVIEW, BACKFILL, VERIFY, ROTATE }

    public static void main(String[] args) {
        try {
            if (args.length != 1) {
                throw new IllegalArgumentException();
            }
            Mode mode = Mode.valueOf(args[0].toUpperCase(Locale.ROOT));
            var cipher = new FaceEmbeddingCipher();
            cipher.requireConfigured();
            String url = requiredEnvironment("FACE_MIGRATION_JDBC_URL");
            if (!url.startsWith("jdbc:mysql://")) {
                throw new IllegalArgumentException();
            }
            try (Connection connection = DriverManager.getConnection(url,
                    requiredEnvironment("FACE_MIGRATION_JDBC_USER"), requiredEnvironment("FACE_MIGRATION_JDBC_PASSWORD"))) {
                Summary summary = run(connection, mode, cipher);
                System.out.printf("%s complete: %d samples, %d legacy before, %d non-active keys before, %d updated%n",
                        mode, summary.samples(), summary.legacy(), summary.nonActive(), summary.updated());
            }
        } catch (SQLException | RuntimeException ex) {
            // JDBC exception messages may include connection details; never print them.
            System.err.println("Face embedding operation failed. Keep biometric traffic stopped and verify the database "
                    + "state before retrying. See docs/face-enrollment.md.");
            System.exit(1);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException();
        }
        return value;
    }

    static Summary run(Connection connection, Mode mode, FaceEmbeddingCipher cipher) throws SQLException {
        cipher.requireConfigured();
        boolean writes = mode == Mode.BACKFILL || mode == Mode.ROTATE;
        connection.setReadOnly(!writes);
        connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        connection.setAutoCommit(false);
        try {
            // Validate every input before issuing updates, then re-read and verify before committing.
            Summary before = scan(connection, cipher, mode == Mode.VERIFY || mode == Mode.ROTATE ? Mode.VERIFY : Mode.PREVIEW);
            if (!writes) {
                connection.rollback();
                return before;
            }
            Summary changed = scan(connection, cipher, mode);
            Summary after = scan(connection, cipher, Mode.VERIFY);
            long expectedUpdates = mode == Mode.BACKFILL ? before.legacy() : before.nonActive();
            long expectedNonActive = mode == Mode.ROTATE ? 0 : before.nonActive();
            if (changed.updated() != expectedUpdates || after.samples() != before.samples()
                    || after.nonActive() != expectedNonActive) {
                throw new SQLException("Face embedding migration verification failed");
            }
            connection.commit();
            return new Summary(before.samples(), before.legacy(), before.nonActive(), changed.updated());
        } catch (SQLException | RuntimeException ex) {
            connection.rollback();
            throw ex;
        }
    }

    private record PageRow(byte[] id, StoredFaceSample sample) {
    }

    record Summary(long samples, long legacy, long nonActive, long updated) {
    }

    private static Summary scan(Connection connection, FaceEmbeddingCipher cipher, Mode mode) throws SQLException {
        long samples = 0;
        long legacy = 0;
        long nonActive = 0;
        long updated = 0;
        byte[] previous = null;
        List<PageRow> page;
        do {
            page = readPage(connection, previous);
            for (PageRow row : page) {
                StoredFaceSample sample = row.sample();
                Change change = transform(cipher, mode, sample);
                samples++;
                if (change.legacy()) {
                    legacy++;
                }
                if (change.nonActive()) {
                    nonActive++;
                }
                if (change.replacement() != null) {
                    try (var statement = connection.prepareStatement(REPLACE)) {
                        statement.setBytes(1, change.replacement());
                        statement.setBytes(2, row.id());
                        statement.setBytes(3, sample.embedding());
                        if (statement.executeUpdate() != 1) {
                            throw new SQLException("Face embedding changed during offline migration");
                        }
                    }
                    updated++;
                }
                if (change.legacy()) {
                    Arrays.fill(sample.embedding(), (byte) 0);
                }
                previous = row.id();
            }
        } while (page.size() == PAGE_SIZE);
        return new Summary(samples, legacy, nonActive, updated);
    }

    private static List<PageRow> readPage(Connection connection, byte[] previous) throws SQLException {
        String sql = SCAN + (previous == null ? "" : "WHERE s.id > ? ") + "ORDER BY s.id LIMIT " + PAGE_SIZE;
        try (var statement = connection.prepareStatement(sql)) {
            if (previous != null) {
                statement.setBytes(1, previous);
            }
            try (ResultSet rs = statement.executeQuery()) {
                List<PageRow> rows = new ArrayList<>();
                while (rs.next()) {
                    byte[] id = rs.getBytes(1);
                    var sample = new StoredFaceSample(uuid(id), uuid(rs.getBytes(2)), uuid(rs.getBytes(3)),
                            rs.getInt(4), rs.getBytes(5), rs.getInt(6), rs.getString(7), rs.getString(8), rs.getString(9));
                    rows.add(new PageRow(id, sample));
                }
                return rows;
            }
        }
    }

    private static UUID uuid(byte[] bytes) {
        if (bytes == null || bytes.length != 16) {
            throw new FaceEmbeddingCipher.StorageException("Invalid face embedding database identifiers");
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    record Change(boolean legacy, boolean nonActive, byte[] replacement) {
    }

    static Change transform(FaceEmbeddingCipher cipher, Mode mode, StoredFaceSample sample) {
        cipher.requireConfigured();
        byte[] blob = sample.embedding();
        if (FaceEmbeddingCipher.hasEnvelopeMarker(blob)) {
            byte[] plaintext = cipher.open(sample);
            try {
                boolean nonActive = !cipher.usesActiveKey(blob);
                return new Change(false, nonActive,
                        mode == Mode.ROTATE && nonActive ? reseal(cipher, sample, plaintext) : null);
            } finally {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
        if (mode != Mode.PREVIEW && mode != Mode.BACKFILL) {
            throw new FaceEmbeddingCipher.StorageException("Legacy face embedding requires offline backfill");
        }
        FaceEmbeddingCipher.identity(sample);
        validateLegacy(blob);
        return new Change(true, false, mode == Mode.BACKFILL ? reseal(cipher, sample, blob) : null);
    }

    private static byte[] reseal(FaceEmbeddingCipher cipher, StoredFaceSample sample, byte[] plaintext) {
        byte[] replacement = cipher.seal(sample, plaintext);
        var roundTrip = new StoredFaceSample(sample.id(), sample.enrollmentId(), sample.employeeId(), sample.slot(),
                replacement, sample.dimension(), sample.modelId(), sample.modelVersion(), sample.preprocessingVersion());
        byte[] verified = cipher.open(roundTrip);
        try {
            if (!Arrays.equals(verified, plaintext)) {
                throw new FaceEmbeddingCipher.StorageException("Face embedding migration round-trip failed");
            }
        } finally {
            Arrays.fill(verified, (byte) 0);
        }
        return replacement;
    }

    private static void validateLegacy(byte[] blob) {
        if (blob == null || blob.length != FaceEmbeddingCipher.EMBEDDING_BYTES) {
            throw new FaceEmbeddingCipher.StorageException("Invalid legacy face embedding length");
        }
        ByteBuffer buffer = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN);
        double squaredNorm = 0;
        while (buffer.hasRemaining()) {
            double value = buffer.getFloat();
            squaredNorm += value * value;
        }
        if (!Double.isFinite(squaredNorm) || Math.abs(Math.sqrt(squaredNorm) - 1.0) > 0.05) {
            throw new FaceEmbeddingCipher.StorageException("Invalid legacy face embedding vector");
        }
    }
}
