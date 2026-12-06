package com.pandora.coreservice.retention;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceRetentionConfigurationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(EvidenceRetentionConfiguration.class);

    @Test
    void defaultsToNoJobEvenWhenRootIsSet() {
        context.withPropertyValues("solips.evidence-retention.root=unused").run(result -> {
            assertThat(result).doesNotHaveBean(EvidenceRetentionConfiguration.Job.class);
            assertThat(result).doesNotHaveBean(ScheduledTaskHolder.class);
        });
    }

    @Test
    void enabledJobRequiresAnExplicitRoot() {
        context.withPropertyValues("solips.evidence-retention.enabled=true").run(result -> {
            assertThat(result).hasFailed();
            assertThat(result.getStartupFailure()).hasRootCauseMessage(
                    "Enabling evidence retention requires an explicit managed root");
        });
    }

    @Test
    void optedInJobRegistersAScheduleWithoutOpeningTheConfiguredRoot() {
        context.withPropertyValues("solips.evidence-retention.enabled=true",
                "solips.evidence-retention.root=" + Path.of("unused-retention-config-test").toAbsolutePath())
                .run(result -> {
                    assertThat(result).hasSingleBean(EvidenceRetentionConfiguration.Job.class);
                    assertThat(result.getBean(ScheduledTaskHolder.class).getScheduledTasks()).hasSize(1);
                });
    }
}
