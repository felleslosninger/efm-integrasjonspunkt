package no.difi.meldingsutveksling.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

@Slf4j
@EnableAsync
@Configuration
@Import(TaskExecutorConfig.class)
@RequiredArgsConstructor
public class AsyncConfig implements AsyncConfigurer {

    private static final int RESPONSE_STATUS_SENDER_THREADS = 2;
    private static final int RESPONSE_STATUS_SENDER_QUEUE_CAPACITY = 10_000;
    private static final int RESPONSE_STATUS_SENDER_SHUTDOWN_SECONDS = 10;

    private final TaskExecutor threadPoolTaskExecutor;
    private final IntegrasjonspunktProperties props;

    @Override
    public Executor getAsyncExecutor() {
        return threadPoolTaskExecutor;
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return (ex, method, params) -> {
            Class<?> targetClass = method.getDeclaringClass();
            Logger logger = LoggerFactory.getLogger(targetClass);
            logger.error(ex.getMessage(), ex);
        };
    }

    @Bean
    public ThreadPoolTaskExecutor dpiReceiptExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(props.getDpi().getMpcConcurrency());
        executor.setMaxPoolSize(props.getDpi().getMpcConcurrency());
        executor.setQueueCapacity(0);

        return executor;
    }

    /**
     * Sends status messages (MOTTATT/LEVERT) in the background, so the caller is not held up.
     * A fixed number of threads and a bounded queue; when the queue is full the status message
     * is rejected and logged by {@link no.difi.meldingsutveksling.nextmove.ResponseStatusSender}.
     */
    @Bean
    public ThreadPoolTaskExecutor responseStatusSenderExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(RESPONSE_STATUS_SENDER_THREADS);
        executor.setMaxPoolSize(RESPONSE_STATUS_SENDER_THREADS);
        executor.setQueueCapacity(RESPONSE_STATUS_SENDER_QUEUE_CAPACITY);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(RESPONSE_STATUS_SENDER_SHUTDOWN_SECONDS);
        // Daemon threads, so a send that hangs (e.g. unreachable broker) cannot keep the JVM alive after shutdown
        executor.setDaemon(true);
        executor.setThreadNamePrefix("response-status-sender-");
        executor.setTaskDecorator(new MdcTaskDecorator());

        return executor;
    }
}
