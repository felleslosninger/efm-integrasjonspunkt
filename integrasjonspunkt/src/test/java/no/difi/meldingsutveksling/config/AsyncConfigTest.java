package no.difi.meldingsutveksling.config;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncConfigTest {

    @Test
    void responseStatusSenderExecutorIsBoundedAndCannotBlockShutdown() {
        ThreadPoolTaskExecutor executor = new AsyncConfig(null, null).responseStatusSenderExecutor();

        assertThat(executor.getCorePoolSize()).isEqualTo(2);
        assertThat(executor.getMaxPoolSize()).isEqualTo(2);
        assertThat(executor.getQueueCapacity()).isEqualTo(10_000);
        assertThat(executor.isDaemon()).isTrue();
    }
}
