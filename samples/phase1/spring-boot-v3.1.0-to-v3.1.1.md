---
repo: spring-projects/spring-boot
fromRef: v3.1.0
toRef: v3.1.1
commitsAnalyzed: 200
model: claude-sonnet-4-5
inputTokens: 4504
outputTokens: 746
costUsd: 0.0247
latencyMs: 14613
---

## What's New

### Features

- Add support for multiple tracing propagation formats, allowing configuration of multiple propagation types simultaneously
- Support encrypted PKCS8 private keys in SSL bundles for enhanced security
- Add JavaVersion.TWENTY constant for Java 20 support
- Expose spring.ssl bundle keys for programmatic access
- Support reporting of custom Log4J2 log levels from the LoggersEndpoint
- Set authSource in MongoDB Docker Compose connection details for improved container configuration
- Add @AliasFor annotation to EndpointCloudFoundryExtension for better annotation semantics

### Bug Fixes

- Fix Redis URL property userinfo parsing to correctly handle authentication credentials
- Fix validation of process args metadata in Paketo system tests
- Stop using an infinite timeout for connecting to Hazelcast to prevent indefinite blocking
- Allow package-private main classes to be used with Devtools
- Validate constructor-bound configuration properties that implement Validator interface
- Don't migrate properties that cause a circular reference during property migration
- Apply additional sources only once when using SpringApplication.from() to prevent duplicate configuration
- Add @DynamicPropertySource to ordered list of property sources for consistent property resolution
- Remove accidentally committed code

### Breaking Changes

- Adapt to deprecation of rejectIllegalHeader in Tomcat configuration

### Other Changes

- Enable LoaderIntegrationTests, Gradle plugin tests, and Paketo builder system tests on Java 20
- Enable predictive test selection for improved test performance (opt-in for local builds)
- Print thread dumps when PR build is cancelled for better debugging
- Use ephemeral port for Hazelcast in tests to avoid port conflicts
- Protect against unconstrained dependencies in starters for better dependency management
- Update Data REST starter description to mention Spring MVC requirement
- Drop STS plugins from Eclipse setup
- Improve OAuth2 Client section of documentation
- Move property notes up to external configuration section in documentation
- Fix typo in Docker Compose documentation
- Upgrade CI images to ubuntu:jammy-20230522

**Dependency Upgrades:**
- Spring Framework 6.0.10
- Spring Data 2023.0.1
- Spring Security 5.7.9
- Spring AMQP 3.0.5
- Spring Integration 6.1.1
- Spring GraphQL 1.1.5
- Spring LDAP 3.0.4
- Spring Retry 2.0.2
- Spring Session 2021.2.2
- Micrometer 1.11.1
- Micrometer Tracing 1.1.2
- Reactor 2022.0.8
- Hibernate 6.2.4.Final
- Tomcat 10.1.10
- Netty 4.1.94.Final
- Undertow 2.3.7.Final
- Jackson 2.15.2
- Kafka 3.4.1
- Logback 1.4.8
- Hazelcast 5.2.4
- Infinispan 14.0.11.Final
- Kotlin 1.8.22
- Lombok 1.18.28
- Testcontainers 1.18.3