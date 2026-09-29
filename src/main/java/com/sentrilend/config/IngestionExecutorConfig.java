package com.sentrilend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Executor for concurrent settlement-row processing: one virtual thread per
 * row. Each row's work is a blocking JDBC call, the exact I/O-bound shape
 * virtual threads are designed for — a thread blocked on that call unmounts
 * from its OS carrier thread, so thousands of concurrent rows don't require
 * thousands of OS threads. Actual concurrency is bounded downstream by
 * {@code SettlementIngestionService}'s semaphore, not by this executor.
 */
@Configuration(proxyBeanMethods = false)
public class IngestionExecutorConfig {

    @Bean(destroyMethod = "shutdown")
    public ExecutorService settlementIngestionExecutor() {
        return Executors.newThreadPerTaskExecutor(Thread.ofVirtual().factory());
    }
}
