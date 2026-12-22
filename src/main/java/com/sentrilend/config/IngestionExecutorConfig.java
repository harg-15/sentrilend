package com.sentrilend.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Threads for settlement ingestion. Two pools, because a batch waits for its
 * rows: if both shared one pool, enough waiting batches would leave no thread
 * for any row and nothing would ever finish.
 * <p>
 * These were virtual threads once. They hung under load in a one-CPU Java 21
 * container, and the benchmark had shown no gain from them: the number of
 * database connections is the limit here, not the number of threads.
 * <p>
 * The queues need no bound of their own: a batch queues at most 500 rows at a
 * time, and a queued batch is just an id whose rows are already saved.
 */
@Configuration(proxyBeanMethods = false)
public class IngestionExecutorConfig {

    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService settlementBatchExecutor() {
        return Executors.newFixedThreadPool(2, Thread.ofPlatform().daemon().name("settlement-batch-", 0).factory());
    }

    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService settlementRowExecutor(
            @Value("${settlement.ingestion.max-concurrent-db-calls:15}") int threads) {
        return Executors.newFixedThreadPool(threads, Thread.ofPlatform().daemon().name("settlement-row-", 0).factory());
    }
}
