package no.difi.meldingsutveksling.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ErrorHandler;

@Configuration
public class TaskSchedulerConfiguration {

    @Bean(destroyMethod = "shutdown")
    public ThreadPoolTaskScheduler threadPoolTaskScheduler() {
        return createTaskScheduler(new ScheduledTaskErrorHandler());
    }

    static ThreadPoolTaskScheduler createTaskScheduler(ErrorHandler errorHandler) {
        ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
        taskScheduler.setThreadNamePrefix("TaskScheduler");
        taskScheduler.setPoolSize(getPoolSize());
        taskScheduler.setWaitForTasksToCompleteOnShutdown(true);
        taskScheduler.setErrorHandler(errorHandler);
        return taskScheduler;
    }

    private static int getPoolSize() {
        int availableProcessors = Runtime.getRuntime().availableProcessors();
        return Math.max(6, availableProcessors - 1);
    }
}
