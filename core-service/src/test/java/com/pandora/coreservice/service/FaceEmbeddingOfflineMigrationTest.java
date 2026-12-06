package com.pandora.coreservice.service;

import com.pandora.coreservice.repo.StoredFaceSample;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import static com.pandora.coreservice.service.FaceEmbeddingCipherTest.NEW;
import static com.pandora.coreservice.service.FaceEmbeddingCipherTest.OLD;
import static com.pandora.coreservice.service.FaceEmbeddingCipherTest.cipher;
import static com.pandora.coreservice.service.FaceEmbeddingCipherTest.sample;
import static com.pandora.coreservice.service.FaceEmbeddingCipherTest.vector;
import static com.pandora.coreservice.service.FaceEmbeddingCipherTest.withBlob;
import static com.pandora.coreservice.service.FaceEmbeddingOfflineMigration.Mode.BACKFILL;
import static com.pandora.coreservice.service.FaceEmbeddingOfflineMigration.Mode.PREVIEW;
import static com.pandora.coreservice.service.FaceEmbeddingOfflineMigration.Mode.ROTATE;
import static com.pandora.coreservice.service.FaceEmbeddingOfflineMigration.Mode.VERIFY;
import static com.pandora.coreservice.service.FaceEmbeddingOfflineMigration.transform;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FaceEmbeddingOfflineMigrationTest {

    @Test
    void previewAndBackfillPreserveLegacyVectorAndRerunIsIdempotent() {
        var cipher = cipher();
        var legacy = sample(vector());
        var preview = transform(cipher, PREVIEW, legacy);
        assertThat(preview.legacy()).isTrue();
        assertThat(preview.replacement()).isNull();
        assertThatThrownBy(() -> transform(cipher, VERIFY, legacy))
                .isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        assertThatThrownBy(() -> cipher.open(legacy)).isInstanceOf(FaceEmbeddingCipher.StorageException.class);

        var converted = withBlob(legacy, transform(cipher, BACKFILL, legacy).replacement());
        assertThat(cipher.open(converted)).containsExactly(vector());
        assertThat(transform(cipher, VERIFY, converted).legacy()).isFalse();
        assertThat(transform(cipher, BACKFILL, converted).replacement()).isNull();
    }

    @Test
    void neverBackfillsBrokenEnvelopesOrInvalidLegacyVectors() {
        var cipher = cipher();
        var legacy = sample(vector());
        byte[] damaged = transform(cipher, BACKFILL, legacy).replacement();
        damaged[0] ^= 1;
        assertThatThrownBy(() -> transform(cipher, BACKFILL, withBlob(legacy, damaged)))
                .isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        assertThatThrownBy(() -> transform(cipher, PREVIEW, withBlob(legacy, new byte[2048])))
                .isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        assertThatThrownBy(() -> transform(cipher, BACKFILL, withBlob(legacy, new byte[]{1, 2, 3})))
                .isInstanceOf(FaceEmbeddingCipher.StorageException.class);
    }

    @Test
    void rotationReencryptsHistoricalRowsWithoutRequiringOldKeysAfterwards() {
        var oldCipher = cipher();
        var newCipher = new FaceEmbeddingCipher("new", OLD + "," + NEW);
        var newOnly = new FaceEmbeddingCipher("new", NEW);
        var row = sample(null);
        var older = withBlob(row, oldCipher.seal(row, vector()));
        assertThat(transform(newCipher, VERIFY, older).nonActive()).isTrue();
        var rekeyed = withBlob(row, transform(newCipher, ROTATE, older).replacement());
        assertThat(newOnly.open(rekeyed)).containsExactly(vector());
        assertThat(transform(newOnly, ROTATE, rekeyed).replacement()).isNull();
    }

    @Test
    void backfillCommitsOnlyAfterReadingBackAndAuthenticatingTheStoredBlob() throws Exception {
        var legacy = sample(vector());
        var connection = mock(Connection.class);
        var update = mock(PreparedStatement.class);
        byte[][] databaseBlob = {legacy.embedding().clone()};
        byte[][] replacement = {null};
        doAnswer(call -> {
            replacement[0] = call.<byte[]>getArgument(1).clone();
            return null;
        }).when(update).setBytes(eq(1), any(byte[].class));
        when(update.executeUpdate()).thenAnswer(call -> {
            databaseBlob[0] = replacement[0];
            return 1;
        });
        when(connection.prepareStatement(anyString())).thenAnswer(call -> {
            if (call.<String>getArgument(0).startsWith("UPDATE")) {
                return update;
            }
            var statement = mock(PreparedStatement.class);
            var row = sqlRow(legacy, databaseBlob[0].clone());
            when(statement.executeQuery()).thenReturn(row);
            return statement;
        });
        var cipher = cipher();
        var summary = FaceEmbeddingOfflineMigration.run(connection, BACKFILL, cipher);
        assertThat(summary).isEqualTo(new FaceEmbeddingOfflineMigration.Summary(1, 1, 0, 1));
        assertThat(cipher.open(withBlob(legacy, databaseBlob[0]))).containsExactly(vector());
        verify(update).executeUpdate();
        verify(connection).commit();
    }

    private static ResultSet sqlRow(StoredFaceSample sample, byte[] blob) throws SQLException {
        var rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true, false);
        when(rows.getBytes(1)).thenReturn(binary(sample.id()));
        when(rows.getBytes(2)).thenReturn(binary(sample.enrollmentId()));
        when(rows.getBytes(3)).thenReturn(binary(sample.employeeId()));
        when(rows.getInt(4)).thenReturn(sample.slot());
        when(rows.getBytes(5)).thenReturn(blob);
        when(rows.getInt(6)).thenReturn(sample.dimension());
        when(rows.getString(7)).thenReturn(sample.modelId());
        when(rows.getString(8)).thenReturn(sample.modelVersion());
        when(rows.getString(9)).thenReturn(sample.preprocessingVersion());
        return rows;
    }

    private static byte[] binary(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    @Test
    void backfillRollsBackWhenPrevalidationFails() throws Exception {
        var connection = mock(Connection.class);
        var statement = mock(java.sql.PreparedStatement.class);
        var rows = mock(java.sql.ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(true, false);
        when(rows.getBytes(1)).thenReturn(new byte[16]);
        when(rows.getBytes(2)).thenReturn(new byte[16]);
        when(rows.getBytes(3)).thenReturn(new byte[16]);
        when(rows.getBytes(5)).thenReturn(new byte[0]);
        when(rows.getInt(6)).thenReturn(512);
        when(rows.getString(7)).thenReturn("model");
        when(rows.getString(8)).thenReturn("hash");
        when(rows.getString(9)).thenReturn("prep");

        assertThatThrownBy(() -> FaceEmbeddingOfflineMigration.run(connection, BACKFILL, cipher()))
                .isInstanceOf(FaceEmbeddingCipher.StorageException.class);
        verify(connection).rollback();
        verify(connection, never()).commit();
        verify(statement, never()).executeUpdate();
    }
}
