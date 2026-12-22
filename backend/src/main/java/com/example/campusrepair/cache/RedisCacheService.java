package com.example.campusrepair.cache;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
@RequiredArgsConstructor
public class RedisCacheService {

    public static final String NULL_VALUE = "__NULL__";

    private final StringRedisTemplate redis;

    @Value("${app.cache.enabled:false}")
    private boolean enabled;

    @Value("${app.cache.default-ttl-seconds:300}")
    private long defaultTtlSeconds;

    public boolean available() {
        // 探活失败不抛异常，调用方按“缓存不可用”走降级
        if (!enabled) {
            return false;
        }
        try {
            redis.hasKey("__cache_ping__");
            return true;
        } catch (Exception e) {
            log.warn("[CACHE] Redis 不可用，降级为本地模式: {}", e.getMessage());
            return false;
        }
    }

    public String get(String key) {
        if (!available()) {
            return null;
        }
        try {
            return redis.opsForValue().get(key);
        } catch (Exception e) {
            log.warn("[CACHE] GET 失败 key={} reason={}", key, e.getMessage());
            return null;
        }
    }

    public void set(String key, String value, Duration ttl) {
        // ?????TTL???????????key?????
        if (!available()) {
            return;
        }
        try {
            redis.opsForValue().set(key, value == null ? NULL_VALUE : value, jitter(ttl));
        } catch (Exception e) {
            log.warn("[CACHE] SET 失败 key={} reason={}", key, e.getMessage());
        }
    }

    public void set(String key, String value) {
        set(key, value, Duration.ofSeconds(defaultTtlSeconds));
    }

    public String getDel(String key) {
        if (!available()) {
            return null;
        }
        try {
            return redis.opsForValue().getAndDelete(key);
        } catch (Exception e) {
            log.warn("[CACHE] GETDEL 失败 key={} reason={}", key, e.getMessage());
            return null;
        }
    }

    public void delete(String key) {
        if (!available()) {
            return;
        }
        try {
            redis.delete(key);
        } catch (Exception e) {
            log.warn("[CACHE] DEL 失败 key={} reason={}", key, e.getMessage());
        }
    }

    public Boolean setIfAbsent(String key, String value, Duration ttl) {
        // SETNX???MQ/???????????
        if (!available()) {
            return false;
        }
        try {
            return redis.opsForValue().setIfAbsent(key, value, jitter(ttl));
        } catch (Exception e) {
            log.warn("[CACHE] SETNX 失败 key={} reason={}", key, e.getMessage());
            return false;
        }
    }

    public Long increment(String key, int delta, Duration ttl) {
        // ???????????TTL??????????
        if (!available()) {
            return null;
        }
        try {
            Long value = redis.opsForValue().increment(key, delta);
            if (value != null && value == 1L) {
                redis.expire(key, jitter(ttl));
            }
            return value;
        } catch (Exception e) {
            log.warn("[CACHE] INCR 失败 key={} reason={}", key, e.getMessage());
            return null;
        }
    }

    public void hIncrement(String key, String field, int delta, Duration ttl) {
        // Hash???????/????????
        if (!available()) {
            return;
        }
        try {
            redis.opsForHash().increment(key, field, delta);
            redis.expire(key, jitter(ttl));
        } catch (Exception e) {
            log.warn("[CACHE] HINCRBY 失败 key={} field={} reason={}", key, field, e.getMessage());
        }
    }

    public Map<String, String> hGetAll(String key) {
        if (!available()) {
            return Map.of();
        }
        try {
            Map<Object, Object> raw = redis.opsForHash().entries(key);
            Map<String, String> result = new HashMap<>();
            raw.forEach((k, v) -> result.put(String.valueOf(k), String.valueOf(v)));
            return result;
        } catch (Exception e) {
            log.warn("[CACHE] HGETALL 失败 key={} reason={}", key, e.getMessage());
            return Map.of();
        }
    }

    public Long ttlSeconds(String key) {
        if (!available()) {
            return null;
        }
        try {
            return redis.getExpire(key);
        } catch (Exception e) {
            log.warn("[CACHE] TTL 失败 key={} reason={}", key, e.getMessage());
            return null;
        }
    }

    private Duration jitter(Duration ttl) {
        // TTL?????TTL?????0~10%???
        long seconds = Math.max(1, ttl.getSeconds());
        long spread = Math.max(1, seconds / 10);
        return Duration.ofSeconds(seconds + ThreadLocalRandom.current().nextLong(0, spread + 1));
    }
}
