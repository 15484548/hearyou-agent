package com.hearyou.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Dedicated IO Thread Pool for CompletableFuture orchestration.
 * Explicitly avoids ForkJoinPool.commonPool() starvation under high-concurrency LLM/RAG/Redis IO.
 */
@Configuration
public class AsyncExecutorConfig {

    @Value("${hearyou.executor.io-core-pool-size:16}")
    private int corePoolSize;

    @Value("${hearyou.executor.io-max-pool-size:64}")
    private int maxPoolSize;

    @Value("${hearyou.executor.io-queue-capacity:200}")
    private int queueCapacity;

    @Bean(name = "ioExecutor")
    public Executor ioExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("hearyou-io-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(15);
        executor.initialize();
        return executor;
    }
}
