package com.sentrilend;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Base for tests of the whole app against real Postgres, with the real Flyway schema.
 * Subclasses add {@code @EnabledIfDockerAvailable}, which isn't inherited. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "demo.enabled=true",
        // Recovery is triggered by hand in tests, so timing can't affect them.
        "settlement.ingestion.recovery-initial-delay-ms=3600000",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
        "spring.datasource.driver-class-name=org.postgresql.Driver"})
@ActiveProfiles("test")
public abstract class PostgresTest {

    // Shared by all subclasses and started once: Spring caches a context
    // between classes, so its database has to stay up as well.
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }
}
