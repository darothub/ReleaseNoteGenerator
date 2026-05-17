plugins {
    kotlin("jvm") version "2.2.21"
    kotlin("plugin.spring") version "2.2.21"
    id("org.springframework.boot") version "4.0.6"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.darothub"
version = "0.0.1-SNAPSHOT"
description = "ReleaseNoteGenerator"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // Spring Boot
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    // Kotlin
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")

    // Anthropic Java SDK
    implementation("com.anthropic:anthropic-java:2.26.0")

    // GitHub REST API — using Spring's RestClient directly (avoids Jackson 2.x conflict with kohsuke/github-api)

    // LangGraph4j — agent orchestration (Phase 4)
    implementation("org.bsc.langgraph4j:langgraph4j-core:1.5.14")

    // Phase 5 — RAG / pgvector
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.postgresql:postgresql")
    implementation("org.flywaydb:flyway-core")
    // Flyway 10+ (used by Spring Boot 4) requires a separate PostgreSQL module
    implementation("org.flywaydb:flyway-database-postgresql")

    // Phase 6 — response caching
    implementation("org.springframework.boot:spring-boot-starter-cache")
    implementation("com.github.ben-manes.caffeine:caffeine")

    // Structured JSON logging
    implementation("net.logstash.logback:logstash-logback-encoder:8.1")

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("io.mockk:mockk:1.14.2")
    testImplementation("org.testcontainers:postgresql:1.21.1")
    testImplementation("org.testcontainers:junit-jupiter:1.21.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// Pin the Spring Boot main class — otherwise bootRun/bootJar fail when
// EvalRunnerKt is also on the classpath (two top-level main() functions).
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    mainClass.set("com.darothub.releasenotegenerator.ReleaseNoteGeneratorApplicationKt")
}
tasks.named<JavaExec>("bootRun") {
    mainClass.set("com.darothub.releasenotegenerator.ReleaseNoteGeneratorApplicationKt")
}

// ── Eval suite ───────────────────────────────────────────────────────────────
// Usage: set -a && source .env && set +a && ./gradlew evalRun
// Reads test cases from evals/testcases/*.json
// Writes timestamped report to evals/runs/
tasks.register<JavaExec>("benchmarkRun") {
    group = "benchmark"
    description = "Run the Phase 6 optimization benchmark and write a report to benchmarks/"
    dependsOn("classes")
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.darothub.releasenotegenerator.optimization.Phase6BenchmarkRunnerKt")
}

tasks.register<JavaExec>("evalRun") {
    group = "eval"
    description = "Run the eval suite against the naive baseline and write a report to evals/runs/"
    dependsOn("classes")
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.darothub.releasenotegenerator.eval.EvalRunnerKt")
}
