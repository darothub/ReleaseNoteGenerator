---
repo: JetBrains/kotlin
fromRef: v1.9.0
toRef: v1.9.10
commitsAnalyzed: 35
model: claude-sonnet-4-5
inputTokens: 1095
outputTokens: 598
costUsd: 0.0123
latencyMs: 11030
---

## What's New

### Features

- **[Kotlin/Native]** Pick minimal iOS/tvOS deployment target automatically based on the Xcode version for improved compatibility
- **[Kotlin/Native]** Use `platform_version` instead of `sdk_version` and `os_version_min` for better platform targeting

### Bug Fixes

- **[Kotlin/JVM]** Fix false-positive `ABSTRACT_MEMBER_NOT_IMPLEMENTED` error when compiling with JDK 21
- **[Kotlin/JVM]** Do not copy static init blocks to inline class's constructor, resolving incorrect bytecode generation
- **[Kotlin/Native]** Fix KT-59167: Address platform version handling issues
- **[Kotlin/Native]** Do not check caches consistency until all of them are built, fixing build failures in incremental compilation scenarios (KT-60371)
- **[Kotlin/Native]** Update minimum OS version for ARM iOS and tvOS simulators
- **[Kotlin/JS]** Fix importing behavior for external interfaces when implementing them (KT-60934)
- **[Kotlin/JS]** Fix exported properties definition for non ES-classes compilation
- **[Kotlin/JS]** Fix JS export names before cross-module references to prevent naming conflicts
- **[Kotlin/JS]** De-optimize equality operator as workaround for comparison issues (KT-57509)
- **[Kotlin/Wasm]** Optimize `when` statements using `br_table` only when all conditions read and compare the same variable, improving performance and correctness
- **[Gradle Plugin]** Fix additional Java resource directories being erased when KGP/JVM plugin is applied

### Compiler & Language

- **[K1 Compiler]** Change how Kotlin sees some of the new JDK 21 collections members for better compatibility
- **[K1 Compiler]** Force propagating deprecation on `NOT_CONSIDERED` JDK members to overrides
- **[K1 Compiler]** Report deprecation on synthetic properties for `NOT_CONSIDERED` JDK members
- **[K1 Compiler]** Enhance deprecation messages for `getFirst`/`getLast` JDK 21 members

### Other Changes

- Catch `NoClassDefFoundError` when `BuildScanExtension` is not found, improving Gradle plugin resilience
- Remove gson dependency from compiler fat jar, reducing compiler artifact size
- Add separate test configurations for JDK 21 dependent tests
- Introduce `ResourcesIT` test suite for Gradle plugin testing