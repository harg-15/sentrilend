package com.sentrilend.config;

import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RedissonConfig {

    /**
     * Connect on first use, so the app can start (or restart) while Redis is
     * down, and retry once instead of four times: everything here works
     * without Redis, so waiting for it only makes the page slow.
     */
    @Bean
    public RedissonAutoConfigurationCustomizer connectToRedisLazily() {
        return config -> {
            config.setLazyInitialization(true);
            if (config.isSingleConfig()) {
                config.useSingleServer().setRetryAttempts(1);
            }
        };
    }
}
