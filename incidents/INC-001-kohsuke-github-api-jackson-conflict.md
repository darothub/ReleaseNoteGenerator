# INC-001 — `kohsuke/github-api` Jackson classpath conflict

**Date:** 2026-05-07
**Phase:** 1
**Severity:** Blocker (feature non-functional)
**Status:** Resolved

---

## What I tried to do

The kickoff doc listed `org.kohsuke:github-api` as the GitHub client. I added version `1.327` to `build.gradle.kts` and wrote `GitHubCommitFetcher` using it:

```kotlin
val github = GitHub.connectUsingOAuth(githubToken)
val ghRepo = github.getRepository("$owner/$name")
val comparison = ghRepo.getCompare(fromRef, toRef)
```

The class compiled without errors and all unit tests passed. The problem only surfaced at runtime when the first real HTTP request came in.

---

## What happened

Hitting `POST /generate` returned:

```json
{"errors": ["Handler dispatch failed: java.lang.NoSuchFieldError: SNAKE_CASE"]}
```

On the second attempt to the same endpoint, the error changed to:

```json
{"errors": ["Handler dispatch failed: java.lang.NoClassDefFoundError: Could not initialize class org.kohsuke.github.GitHubClient"]}
```

The app did not crash. Spring caught both exceptions and the `GlobalExceptionHandler` returned a 500. The app log showed the request arriving and `GitHubCommitFetcher` beginning to initialize — then it stopped, with no stack trace, because the failure happened inside the class's static initializer before any logging code ran.

---

## How I debugged it

**Step 1 — Recognize the two-error JVM pattern.**
`NoSuchFieldError` on the first call → `NoClassDefFoundError` on all subsequent calls is a known JVM sequence. When a class's static initializer throws, the JVM marks that class as permanently failed (`ExceptionInInitializerError`). All future attempts to use it throw `NoClassDefFoundError` without retrying initialization. This means the second error is a red herring — the root cause is always the first one.

**Step 2 — Identify what `SNAKE_CASE` refers to.**
`SNAKE_CASE` is a public static final field on `com.fasterxml.jackson.databind.PropertyNamingStrategies`, introduced in Jackson 2.12. `kohsuke/github-api` references it in a static initializer on `GitHubClient` to configure Jackson's object mapper at class load time.

**Step 3 — Inspect the dependency tree.**
Running `./gradlew dependencies --configuration runtimeClasspath` revealed the conflict:

```
tools.jackson.core:jackson-databind:3.1.2          ← pulled in by Spring Boot 4
com.fasterxml.jackson.core:jackson-databind:2.21.2 ← pulled in by jackson-module-kotlin
```

Spring Boot 4 migrated to Jackson 3.x, which adopted a completely new Maven group ID and package namespace: `tools.jackson` instead of `com.fasterxml.jackson`. Both were present on the classpath simultaneously — they are different artifacts with different package names, so Gradle's conflict resolution doesn't deduplicate them.

**Step 4 — Find the exact failure.**
`kohsuke/github-api:1.327` references `com.fasterxml.jackson.databind.PropertyNamingStrategies.SNAKE_CASE`. The `com.fasterxml.jackson.core:jackson-databind:2.21.2` jar is on the classpath, but in Jackson 2.21, `SNAKE_CASE` was removed from `PropertyNamingStrategies` (it had been deprecated since 2.12 in favour of `PropertyNamingStrategies.SnakeCaseStrategy.INSTANCE`). The field lookup fails at static initialization time, poisoning the class permanently.

---

## What I learned

- **Spring Boot 4 is a bigger breaking change than a typical major version bump.** The migration to Jackson 3.x (`tools.jackson`) means any library with a hard dependency on `com.fasterxml.jackson` is a potential landmine. The two packages coexist on the classpath without deduplication, so conflicts are silent until a class is actually loaded.
- **`NoClassDefFoundError` is almost never the real error.** Always look for the `ExceptionInInitializerError` or `NoSuchFieldError`/`NoSuchMethodError` that preceded it.
- **Static initializer failures are invisible in logs** if they happen before the class's logger is constructed. If the app log cuts off mid-request with no error, suspect a static initializer.
- **Compilation success proves nothing about runtime compatibility.** The Jackson conflict only manifests at class load time, not at compile time.

---

## Solution

Dropped `kohsuke/github-api` entirely. Replaced it with Spring Boot's built-in `RestClient` calling the GitHub Compare API directly:

```
GET https://api.github.com/repos/{owner}/{name}/compare/{base}...{head}
```

Wrote four small private data classes annotated with `@JsonIgnoreProperties(ignoreUnknown = true)` to model the response fields we care about (SHA, commit message, author name, date). The full implementation is ~60 lines with no new dependency.

```kotlin
private val client = RestClient.builder()
    .baseUrl("https://api.github.com")
    .defaultHeader("Authorization", "Bearer $githubToken")
    .defaultHeader("Accept", "application/vnd.github+json")
    .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
    .build()
```

**Takeaway on dependency selection:** for a thin wrapper around a well-documented REST API, `RestClient` + data classes is often simpler and more robust than a dedicated client library — especially in a project where the JVM classpath is already dense with framework dependencies.
