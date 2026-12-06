package com.pandora.coreservice.retention;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "solips.evidence-retention", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(EvidenceRetentionConfiguration.Properties.class)
@EnableScheduling
class EvidenceRetentionConfiguration {
    @ConfigurationProperties("solips.evidence-retention")
    record Properties(String root, @DefaultValue("7d") Duration maxAge, @DefaultValue("100") int batchSize) {}

    @Bean
    Job evidenceRetentionJob(Properties properties) {
        if (properties.root() == null || properties.root().isBlank()) {
            throw new IllegalArgumentException("Enabling evidence retention requires an explicit managed root");
        }
        Path root;
        try {
            root = Path.of(properties.root());
        } catch (java.nio.file.InvalidPathException e) {
            throw new IllegalArgumentException("Evidence retention root is invalid");
        }
        return new Job(new EvidenceRetention(root, properties.maxAge(), properties.batchSize()));
    }

    static final class Job {
        private static final Logger log = LoggerFactory.getLogger(Job.class);
        private final EvidenceRetention retention;

        Job(EvidenceRetention retention) {
            this.retention = retention;
        }

        @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1H")
        void cleanup() {
            var batch = retention.run(Instant.now());
            var event = "evidence_retention status={} scanned={} deleted={} errors={}";
            if (batch.errors() != 0 || (batch.status() != EvidenceRetention.Status.COMPLETE
                    && batch.status() != EvidenceRetention.Status.BATCH_LIMIT)) {
                log.warn(event, batch.status(), batch.scanned(), batch.deleted(), batch.errors());
            } else {
                log.info(event, batch.status(), batch.scanned(), batch.deleted(), batch.errors());
            }
        }
    }
}
