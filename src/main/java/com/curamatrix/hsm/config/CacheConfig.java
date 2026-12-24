package com.curamatrix.hsm.config;

import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.SimpleValueWrapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Provides bounded, TTL-aware in-memory caching without external dependencies
 * and a bounded async executor for non-blocking post-commit side effects (SSE broadcasts).
 */
@Configuration
public class CacheConfig {

    public static final String CACHE_TENANT_RATE_LIMIT = "tenantRateLimits";
    public static final String CACHE_TENANT_BRANDING = "tenantBranding";
    public static final String CACHE_TENANT_ACTIVE = "tenantActive";
    public static final String CACHE_DEPARTMENTS = "departments";
    public static final String CACHE_HOSPITAL_SERVICES = "hospitalServices";
    public static final String CACHE_LAB_SERVICES = "labServices";
    public static final String CACHE_ROLE_PAGES = "rolePages";
    public static final String CACHE_USER_ACCESS = "userAccess";
    public static final String CACHE_WS_PEER_TENANT = "wsPeerTenant";
    public static final String CACHE_WS_GROUP_MEMBERS = "wsGroupMembers";

    @Bean
    public CacheManager cacheManager() {
        Map<String, TtlBoundedCache> caches = new ConcurrentHashMap<>();
        caches.put(CACHE_TENANT_RATE_LIMIT, new TtlBoundedCache(CACHE_TENANT_RATE_LIMIT, 5 * 60_000L, 1000));
        caches.put(CACHE_TENANT_BRANDING, new TtlBoundedCache(CACHE_TENANT_BRANDING, 10 * 60_000L, 500));
        caches.put(CACHE_TENANT_ACTIVE, new TtlBoundedCache(CACHE_TENANT_ACTIVE, 5 * 60_000L, 1000));
        caches.put(CACHE_DEPARTMENTS, new TtlBoundedCache(CACHE_DEPARTMENTS, 10 * 60_000L, 1000));
        caches.put(CACHE_HOSPITAL_SERVICES, new TtlBoundedCache(CACHE_HOSPITAL_SERVICES, 5 * 60_000L, 2000));
        caches.put(CACHE_LAB_SERVICES, new TtlBoundedCache(CACHE_LAB_SERVICES, 5 * 60_000L, 2000));
        caches.put(CACHE_ROLE_PAGES, new TtlBoundedCache(CACHE_ROLE_PAGES, 10 * 60_000L, 100));
        caches.put(CACHE_USER_ACCESS, new TtlBoundedCache(CACHE_USER_ACCESS, 2 * 60_000L, 2000));
        caches.put(CACHE_WS_PEER_TENANT, new TtlBoundedCache(CACHE_WS_PEER_TENANT, 2 * 60_000L, 5000));
        caches.put(CACHE_WS_GROUP_MEMBERS, new TtlBoundedCache(CACHE_WS_GROUP_MEMBERS, 2 * 60_000L, 2000));

        return new CacheManager() {
            @Override
            @Nullable
            public Cache getCache(@NonNull String name) {
                return caches.computeIfAbsent(name, key -> new TtlBoundedCache(key, 5 * 60_000L, 1000));
            }

            @Override
            @NonNull
            public Collection<String> getCacheNames() {
                return Collections.unmodifiableSet(caches.keySet());
            }
        };
    }

    @Bean(name = "hsmAsyncExecutor")
    public Executor hsmAsyncExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(250);
        executor.setThreadNamePrefix("hsm-async-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }

    private static final class TtlBoundedCache implements Cache {
        private final String name;
        private final long ttlMillis;
        private final int maxEntries;
        private final ConcurrentHashMap<Object, CacheEntry> store = new ConcurrentHashMap<>();

        private TtlBoundedCache(String name, long ttlMillis, int maxEntries) {
            this.name = name;
            this.ttlMillis = ttlMillis;
            this.maxEntries = maxEntries;
        }

        @Override
        @NonNull
        public String getName() {
            return name;
        }

        @Override
        @NonNull
        public Object getNativeCache() {
            return store;
        }

        @Override
        @Nullable
        public ValueWrapper get(@NonNull Object key) {
            CacheEntry entry = store.get(key);
            if (entry == null) {
                return null;
            }
            if (entry.isExpired()) {
                store.remove(key, entry);
                return null;
            }
            return new SimpleValueWrapper(entry.value);
        }

        @Override
        @SuppressWarnings("unchecked")
        @Nullable
        public <T> T get(@NonNull Object key, @Nullable Class<T> type) {
            ValueWrapper wrapper = get(key);
            return wrapper != null ? (T) wrapper.get() : null;
        }

        @Override
        @SuppressWarnings("unchecked")
        @Nullable
        public <T> T get(@NonNull Object key, @NonNull Callable<T> valueLoader) {
            ValueWrapper existing = get(key);
            if (existing != null) {
                return (T) existing.get();
            }
            try {
                T val = valueLoader.call();
                put(key, val);
                return val;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new ValueRetrievalException(key, valueLoader, ex);
            }
        }

        @Override
        public void put(@NonNull Object key, @Nullable Object value) {
            evictIfFull();
            store.put(key, new CacheEntry(value, System.currentTimeMillis() + ttlMillis));
        }

        @Override
        public void evict(@NonNull Object key) {
            store.remove(key);
        }

        @Override
        public void clear() {
            store.clear();
        }

        private void evictIfFull() {
            if (store.size() < maxEntries) {
                return;
            }
            long now = System.currentTimeMillis();
            store.entrySet().removeIf(e -> e.getValue().expiresAt <= now);
            if (store.size() >= maxEntries) {
                // Bounded safeguard: reset store if capacity remains exceeded by active keys.
                store.clear();
            }
        }

        private record CacheEntry(Object value, long expiresAt) {
            boolean isExpired() {
                return System.currentTimeMillis() > expiresAt;
            }
        }
    }
}
