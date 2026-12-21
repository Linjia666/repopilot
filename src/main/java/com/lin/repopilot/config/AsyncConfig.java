package com.lin.repopilot.config;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
public class AsyncConfig {

    @Bean("cloneJobExecutor")
    public ThreadPoolTaskExecutor cloneJobExecutor(AppProperties properties) {
        AppProperties.Clone clone = properties.getClone();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(clone.getCorePoolSize());
        executor.setMaxPoolSize(clone.getMaxPoolSize());
        executor.setQueueCapacity(clone.getQueueCapacity());
        executor.setThreadNamePrefix("clone-job-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }
}
