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

    @Bean("indexJobExecutor")
    public ThreadPoolTaskExecutor indexJobExecutor(AppProperties properties) {
        AppProperties.Index index = properties.getIndex();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(index.getCorePoolSize());
        executor.setMaxPoolSize(index.getMaxPoolSize());
        executor.setQueueCapacity(index.getQueueCapacity());
        executor.setThreadNamePrefix("index-job-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }

    @Bean("investigationExecutor")
    public ThreadPoolTaskExecutor investigationExecutor(AppProperties properties) {
        AppProperties.Investigation investigation = properties.getInvestigation();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(investigation.getCorePoolSize());
        executor.setMaxPoolSize(investigation.getMaxPoolSize());
        executor.setQueueCapacity(investigation.getQueueCapacity());
        executor.setThreadNamePrefix("investigation-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }

    @Bean("patchExecutor")
    public ThreadPoolTaskExecutor patchExecutor(AppProperties properties) {
        AppProperties.Patch patch = properties.getPatch();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(patch.getCorePoolSize());
        executor.setMaxPoolSize(patch.getMaxPoolSize());
        executor.setQueueCapacity(patch.getQueueCapacity());
        executor.setThreadNamePrefix("patch-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }

    @Bean("impactExecutor")
    public ThreadPoolTaskExecutor impactExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(2);
        executor.setThreadNamePrefix("impact-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }

    @Bean("sandboxExecutor")
    public ThreadPoolTaskExecutor sandboxExecutor(AppProperties properties) {
        AppProperties.Sandbox sandbox = properties.getSandbox();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(sandbox.getCorePoolSize());
        executor.setMaxPoolSize(sandbox.getMaxPoolSize());
        executor.setQueueCapacity(sandbox.getQueueCapacity());
        executor.setThreadNamePrefix("sandbox-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }
}
