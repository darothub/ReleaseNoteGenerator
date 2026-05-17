package com.darothub.releasenotegenerator.config

import org.flywaydb.core.Flyway
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import javax.sql.DataSource

/**
 * Explicit Flyway configuration.
 *
 * Spring Boot 4 dropped FlywayAutoConfiguration — Flyway must be wired manually.
 * The bean name "flyway" is used by @DependsOn("flyway") in ExampleStore so that
 * the migration always runs before any code touches the release_notes_examples table.
 */
@Configuration
class FlywayConfig(private val dataSource: DataSource) {

    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun flyway(): Flyway {
        log.info("Running Flyway migrations...")
        val flyway = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .baselineOnMigrate(false)
            .load()
        val result = flyway.migrate()
        log.info("Flyway: {} migration(s) applied, {} total", result.migrationsExecuted, result.targetSchemaVersion)
        return flyway
    }
}
