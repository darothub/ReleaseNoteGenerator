# INC-002 — `@WebMvcTest` removed in Spring Boot 4

**Date:** 2026-05-07
**Phase:** 1
**Severity:** Blocker (build fails, no tests)
**Status:** Resolved

---

## What I tried to do

To test the controller layer — validating request mapping, `@Valid` rejection of bad input, and JSON response shape — I wrote a standard Spring MVC slice test:

```kotlin
@WebMvcTest(ReleaseNotesController::class)
class ReleaseNotesControllerTest {

    @Autowired lateinit var mockMvc: MockMvc
    @MockitoBean lateinit var service: NaiveReleaseNotesService

    @Test
    fun `returns 200 for valid request`() { ... }
}
```

This is the documented, idiomatic approach for controller testing in Spring Boot 3.x and every major tutorial and reference project uses it.

---

## What happened

Compilation failed immediately with two errors:

```
e: Unresolved reference 'web'
   → import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest

e: Unresolved reference 'WebMvcTest'
   → @WebMvcTest(ReleaseNotesController::class)
```

No runtime error, no version mismatch warning — the class simply did not exist in the dependency.

---

## How I debugged it

**Step 1 — Confirm the dependency is present.**
`spring-boot-starter-test` was in `build.gradle.kts` and was resolving correctly. The issue wasn't a missing dependency declaration.

**Step 2 — Inspect the actual JAR contents.**
Located `spring-boot-test-autoconfigure-4.0.6.jar` in the Gradle cache and listed its classes:

```bash
jar tf spring-boot-test-autoconfigure-4.0.6.jar | grep "\.class"
```

The full class list was:
```
AutoConfigureJson
AutoConfigureJsonTesters
AutoConfigureDataSourceInitialization
JsonTest
JsonTestContextBootstrapper
JsonTesterFactoryBean
JsonTestersAutoConfiguration
JsonTypeExcludeFilter
OnFailureConditionReportContextCustomizerFactory
OverrideAutoConfiguration
TestSliceTestContextBootstrapper
```

No `web` sub-package. No `@WebMvcTest`. No `@WebFluxTest`. No `@AutoConfigureMockMvc`. No `@DataJpaTest`. The entire test slice system had been stripped from `spring-boot-test-autoconfigure`.

**Step 3 — Confirm MockMvc itself still exists.**
Checked `spring-test-7.0.7.jar` (Spring Framework 7's test module):

```bash
jar tf spring-test-7.0.7.jar | grep "MockMvc" | grep -v '\$'
```

Output confirmed `MockMvcBuilders`, `MockMvcRequestBuilders`, `MockMvcResultMatchers`, `DefaultMockMvcBuilder`, etc. — all present. The capability existed, only the autoconfiguration convenience annotation was removed.

---

## What I learned

- **Spring Boot 4 is a cleanup release.** The web test slices (`@WebMvcTest`, `@WebFluxTest`, `@DataJpaTest`, `@DataMongoTest`, etc.) were all removed from `spring-boot-test-autoconfigure`. This is documented in the Spring Boot 4 migration guide, but easy to miss if you assume major version == additive.
- **When a well-known annotation goes missing, check the JAR before searching documentation.** `jar tf` on the relevant artifact gives a definitive answer in seconds and is faster than reading changelogs or Stack Overflow.
- **`@WebMvcTest` was always a convenience wrapper.** It wired together `MockMvcBuilders`, a validator, message converters, and Spring context autoconfiguration. All of those pieces still exist independently in Spring Framework 7.
- **Standalone MockMvc setup is often better than slice tests** for controller unit tests. It loads no Spring context at all, runs in milliseconds, and forces you to be explicit about what's in scope — no implicit autoconfiguration surprises.

---

## Solution

Replaced the Spring context-based test with a pure unit test using `MockMvcBuilders.standaloneSetup()`:

```kotlin
class ReleaseNotesControllerTest {

    private val service = mockk<NaiveReleaseNotesService>()
    private lateinit var mockMvc: MockMvc

    @BeforeEach
    fun setup() {
        val validator = LocalValidatorFactoryBean().also { it.afterPropertiesSet() }
        mockMvc = MockMvcBuilders
            .standaloneSetup(ReleaseNotesController(service))
            .setValidator(validator)
            .setControllerAdvice(GlobalExceptionHandler())
            .build()
    }
}
```

Key points:
- **No Spring context** — `MockMvcBuilders.standaloneSetup()` wires only what you explicitly give it.
- **`LocalValidatorFactoryBean`** activates Jakarta Bean Validation so `@Valid` / `@NotBlank` / `@Pattern` constraints are enforced in tests, matching production behaviour.
- **`setControllerAdvice(GlobalExceptionHandler())`** ensures validation errors return `400 {"errors": [...]}` rather than the default Spring error format.
- **MockK instead of Mockito** — cleaner Kotlin DSL, no `@MockitoBean` annotation needed.

The test suite covers: valid request → 200 with correct JSON shape, blank `repo` → 400, malformed `repo` (no slash) → 400, blank `fromRef` → 400.
