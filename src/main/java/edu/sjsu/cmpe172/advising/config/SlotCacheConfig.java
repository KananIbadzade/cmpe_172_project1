package edu.sjsu.cmpe172.advising.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.sjsu.cmpe172.advising.service.AvailableSlotPages;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.cache.interceptor.LoggingCacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.BatchStrategies;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@EnableCaching
@ConditionalOnProperty(name = "app.slots.cache.enabled", havingValue = "true")
class SlotCacheConfig implements CachingConfigurer {

    @Bean
    RedisCacheManager cacheManager(RedisConnectionFactory connectionFactory, ObjectMapper mapper) {
        var serializer = new Jackson2JsonRedisSerializer<>(mapper, AvailableSlotPages.Page.class);
        var config = RedisCacheConfiguration.defaultCacheConfig()
                .prefixCacheNameWith("advising:v1:")
                .entryTtl(Duration.ofSeconds(30))
                .disableCachingNullValues()
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(serializer));
        // A page load already in progress must finish before eviction can clear it.
        var writer = RedisCacheWriter.lockingRedisCacheWriter(connectionFactory, Duration.ofMillis(25),
                RedisCacheWriter.TtlFunction.just(Duration.ofMinutes(1)), BatchStrategies.scan(100));
        return RedisCacheManager.builder(writer)
                .withCacheConfiguration(AvailableSlotPages.CACHE_NAME, config)
                .disableCreateOnMissingCache()
                .build();
    }

    @Override
    public CacheErrorHandler errorHandler() {
        // A cache error should leave the PostgreSQL booking and browsing paths available.
        return new LoggingCacheErrorHandler();
    }
}
