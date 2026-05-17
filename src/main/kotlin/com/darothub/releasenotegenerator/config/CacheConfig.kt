package com.darothub.releasenotegenerator.config

import com.github.benmanes.caffeine.cache.Caffeine
import org.springframework.cache.caffeine.CaffeineCache
import org.springframework.cache.support.SimpleCacheManager
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.TimeUnit

/**
 * Phase 6 — Response caching with Caffeine.
 *
 * Cache: "releaseNotes"
 *   - Key:  (repo, fromRef, toRef)
 *   - TTL:  4 hours after write
 *   - Max:  500 entries  (a release between two fixed Git refs never changes)
 *
 * Why 4 hours? The diff between two tagged refs is immutable — v1.0.0→v1.1.0
 * is the same at midnight as it is at noon.  A long TTL means repeated calls
 * for the same repo/range (CI pipelines, dashboard refreshes) pay 0 LLM cost.
 */
@Configuration
class CacheConfig {

    @Bean
    fun cacheManager(): SimpleCacheManager {
        val releaseNotesCache = CaffeineCache(
            "releaseNotes",
            Caffeine.newBuilder()
                .maximumSize(500)
                .expireAfterWrite(4, TimeUnit.HOURS)
                .recordStats()   // enables hit-rate metrics via /actuator/caches
                .build()
        )
        return SimpleCacheManager().also { it.setCaches(listOf(releaseNotesCache)) }
    }
}
