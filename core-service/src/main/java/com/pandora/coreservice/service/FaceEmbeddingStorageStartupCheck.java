package com.pandora.coreservice.service;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.SQLException;

@Component
class FaceEmbeddingStorageStartupCheck implements SmartInitializingSingleton {

    private final DataSource dataSource;
    private final FaceEmbeddingCipher cipher;

    FaceEmbeddingStorageStartupCheck(DataSource dataSource, FaceEmbeddingCipher cipher) {
        this.dataSource = dataSource;
        this.cipher = cipher;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!cipher.isConfigured()) {
            return;
        }
        try (var connection = dataSource.getConnection()) {
            FaceEmbeddingOfflineMigration.run(connection, FaceEmbeddingOfflineMigration.Mode.VERIFY, cipher);
        } catch (SQLException | FaceEmbeddingCipher.StorageException ex) {
            throw new IllegalStateException("Face embedding storage verification failed; follow the offline cutover runbook");
        }
    }
}
