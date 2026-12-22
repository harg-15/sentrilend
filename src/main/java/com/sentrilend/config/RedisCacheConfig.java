package com.sentrilend.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.cache.interceptor.LoggingCacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

/**
 * Customizes the auto-configured {@code RedisCacheManager} to serialize
 * cached values as JSON rather than Java serialization: no
 * {@code Serializable} requirement on cached DTOs, and cached values stay
 * human-readable in Redis for debugging.
 * <p>
 * Uses a small dedicated {@link ObjectMapper} rather than the application's
 * shared bean, since {@code RedisCacheManager} is constructed early in
 * context startup (as a dependency of the JPA {@code entityManagerFactory}
 * bean), before the shared mapper is necessarily available. JSR-310 support
 * is registered explicitly for {@code LocalDate}/{@code LocalDateTime}
 * fields on cached DTOs.
 */
@Configuration
public class RedisCacheConfig implements CachingConfigurer {

    /** If Redis is down, log it and read from the database instead of failing. */
    @Override
    public CacheErrorHandler errorHandler() {
        return new LoggingCacheErrorHandler();
    }

    @Bean
    public RedisCacheManagerBuilderCustomizer jsonValueSerializationCustomizer() {
        ObjectMapper cacheObjectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        RedisSerializationContext.SerializationPair<Object> jsonSerializer =
                RedisSerializationContext.SerializationPair.fromSerializer(
                        GenericJackson2JsonRedisSerializer.builder()
                                .objectMapper(cacheObjectMapper)
                                // Embeds a "@class" property in the cached
                                // JSON so a cache hit deserializes back into
                                // the original DTO type instead of a plain
                                // LinkedHashMap.
                                .defaultTyping(true)
                                .build());

        return builder -> builder.cacheDefaults(
                RedisCacheConfiguration.defaultCacheConfig().serializeValuesWith(jsonSerializer));
    }
}
