package com.pandora.coreservice.service;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FaceEmbeddingStorageStartupCheckTest {
    @Test
    void absenceOfKeysDoesNotTouchBiometricStorageAtStartup() {
        var dataSource = mock(DataSource.class);
        new FaceEmbeddingStorageStartupCheck(dataSource, new FaceEmbeddingCipher(null, null))
                .afterSingletonsInstantiated();
        verifyNoInteractions(dataSource);
    }

    @Test
    void configuredBootStopsWhenStorageCannotBeVerifiedWithoutExposingJdbcDiagnostics() throws Exception {
        var dataSource = mock(DataSource.class);
        var connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new SQLException("private JDBC diagnostics"));

        assertThatThrownBy(() -> new FaceEmbeddingStorageStartupCheck(dataSource, FaceEmbeddingCipherTest.cipher())
                .afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("private JDBC diagnostics");
        verify(connection).setReadOnly(true);
        verify(connection).rollback();
        verify(connection).close();
    }
}
