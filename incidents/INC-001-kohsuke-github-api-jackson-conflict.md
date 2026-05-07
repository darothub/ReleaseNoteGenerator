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

The app did not crash. Spring caught both exceptions and the `GlobalExceptionHandler` returned a 500. The app log showed the request arriving and `GitHubCommitFetcher` beginning to initialize — then it stopped, with no stack trace, because the failure happened inside the library's static initializer before any logging code ran.

---

## How I debugged it

**Step 1 — Recognize the two-error JVM pattern.**
`NoSuchFieldError` on the first call → `NoClassDefFoundError` on all subsequent calls is a known JVM sequence. When a class's static initializer throws, the JVM marks that class as permanently failed (`ExceptionInInitializerError`). All future attempts to use it throw `NoClassDefFoundError` without retrying initialization. The second error is always a red herring — the root cause is the first one.

**Step 2 — Find where `SNAKE_CASE` is referenced.**
The reference was never in my code. It is inside `GitHubClient`'s **static initializer** (`<clinit>`) inside the kohsuke library. Confirmed by decompiling `GitHubClient.class` with `javap -verbose`:

```
static {};   ← class static initializer
  ...
  91: getstatic     MAPPER: ObjectMapper
  94: getstatic     com/fasterxml/jackson/databind/PropertyNamingStrategy.SNAKE_CASE
  97: invokevirtual ObjectMapper.setPropertyNamingStrategy(...)
 100: pop
 101: return
```

The constant pool entry is explicit:
```
#1029 = Fieldref   com/fasterxml/jackson/databind/PropertyNamingStrategy.SNAKE_CASE
#1030 = Class      com/fasterxml/jackson/databind/PropertyNamingStrategy
#1033 = Utf8       SNAKE_CASE
#1034 = Utf8       Lcom/fasterxml/jackson/databind/PropertyNamingStrategy;
```

The library configures a static `ObjectMapper` at class load time and calls `.setPropertyNamingStrategy(PropertyNamingStrategy.SNAKE_CASE)` on it, which is what fails.

**Important precision:** it is `PropertyNamingStrategy.SNAKE_CASE` (the **old class**, no "ies"), not `PropertyNamingStrategies.SNAKE_CASE` (the newer class introduced in 2.12). This matters for understanding when it was removed.

**Step 3 — Confirm `SNAKE_CASE` is actually missing from Jackson 2.21.2.**
Decompiled `PropertyNamingStrategy.class` from `jackson-databind:2.21.2`:

```java
// PropertyNamingStrategy in 2.21.2 — no static fields remain
public class PropertyNamingStrategy implements Serializable {
    public String nameForField(...)
    public String nameForGetterMethod(...)
    public String nameForSetterMethod(...)
    public String nameForConstructorParameter(...)
}
```

The field is gone. `SNAKE_CASE` was deprecated on `PropertyNamingStrategy` since Jackson 2.12 (in favour of `PropertyNamingStrategies.SnakeCaseStrategy.INSTANCE` on the new class), and was fully removed in Jackson 2.20. This is tracked in [FasterXML/jackson-databind#4136](https://github.com/FasterXML/jackson-databind/issues/4136).

**Step 4 — Inspect the dependency tree.**
Running `./gradlew dependencies --configuration runtimeClasspath` showed:

```
tools.jackson.core:jackson-databind:3.1.2          ← pulled in by Spring Boot 4
com.fasterxml.jackson.core:jackson-databind:2.21.2 ← pulled in by jackson-module-kotlin
```

Spring Boot 4 migrated to Jackson 3.x, which moved to a completely new package namespace (`tools.jackson` instead of `com.fasterxml.jackson`). These are different Maven artifacts with different package names, so Gradle does not deduplicate them — both versions coexist on the classpath. This means the `SNAKE_CASE` failure was exclusively a Jackson 2.20+ removal issue, not a Jackson 2.x vs 3.x package conflict.

---

## Debugging gap: I did not try `v2.0-rc.6` first

This is an error in my debugging process. The correct sequence should have been:

1. Identify root cause (done — `PropertyNamingStrategy.SNAKE_CASE` removed in Jackson 2.20)
2. **Check if a newer version of `kohsuke/github-api` fixed it** ← I skipped this
3. Only drop the library if no compatible version existed

The issue was already known and filed against the repo as [hub4j/github-api#2166](https://github.com/hub4j/github-api/issues/2166). The maintainer confirmed in the comments: **"Fixed in 2.0 rc6"**. PR [#2182](https://github.com/hub4j/github-api/pull/2182) updated the reference from the removed `PropertyNamingStrategy.SNAKE_CASE` to the correct `PropertyNamingStrategies.SnakeCaseStrategy.INSTANCE`.

So `org.kohsuke:github-api:2.0-rc.6` would have resolved the Jackson 2.21 incompatibility. I should have tried it before replacing the library entirely.

---

## What I learned

- **Always search the library's issue tracker before replacing a dependency.** The failure was a known bug with a published fix. One search would have found it in under a minute.
- **`PropertyNamingStrategy` (old, no "ies") ≠ `PropertyNamingStrategies` (new, with "ies").** The old class had `SNAKE_CASE` as a static constant. The new class (introduced in Jackson 2.12) uses `SnakeCaseStrategy.INSTANCE`. The old constants were fully removed in Jackson 2.20.
- **`NoClassDefFoundError` is almost never the real error.** Always look for the `NoSuchFieldError`/`NoSuchMethodError`/`ExceptionInInitializerError` that preceded it.
- **Static initializer failures are invisible in logs** if they happen before the class's logger is constructed. If the app log cuts off mid-request with no error, suspect a static initializer.
- **Compilation success proves nothing about runtime compatibility.** The Jackson conflict only manifests at class load time, not at compile time.
- **Spring Boot 4 and `com.fasterxml.jackson` coexist.** They are different packages (`tools.jackson` vs `com.fasterxml.jackson`), so libraries using the 2.x API still work as long as `jackson-databind:2.21+` is on the classpath and they don't reference removed APIs.

---

## Solution

Dropped `kohsuke/github-api` and replaced it with Spring Boot's built-in `RestClient` calling the GitHub Compare API directly. This was the right end result, but the path should have included trying `v2.0-rc.6` first.

The `RestClient` approach is simpler and has no external dependency:

```kotlin
private val client = RestClient.builder()
    .baseUrl("https://api.github.com")
    .defaultHeader("Authorization", "Bearer $githubToken")
    .defaultHeader("Accept", "application/vnd.github+json")
    .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
    .build()
```

Four private data classes annotated with `@JsonIgnoreProperties(ignoreUnknown = true)` model the response fields. Total implementation: ~60 lines.

**If `RestClient` had not been an option** (e.g., if the GitHub API response was complex enough to justify a dedicated client library), the correct fix would have been to upgrade to `org.kohsuke:github-api:2.0-rc.6`.
