package no.difi.meldingsutveksling.databases;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@Disabled
@DataJpaTest(properties = {
        "spring.liquibase.enabled=true",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.id.db_structure_naming_strategy=legacy"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
public class PostgresDatabaseIT {

    // manually connect to running container, and log in with :
    // psql -U root integrasjonspunkt
    // then run sql like : select * from conversation;

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16.0")
        .withDatabaseName("integrasjonspunkt")
        .withUsername("root")
        .withPassword("changeit")
        .withInitScript("db/init.sql");

    @PersistenceContext
    private EntityManager entityManager;

    @Test
    void verify_database_has_legacy_sequence() {
        var result = entityManager.createNativeQuery("SELECT nextval('hibernate_sequence')").getSingleResult();
        assertThat(result).isNotNull();
    }

    @Test
    void verify_database_is_correct_version() {
        var result = entityManager.createNativeQuery("SELECT version()").getSingleResult();
        assertThat(result.toString()).contains("PostgreSQL");
    }

    @Test
    @SuppressWarnings("unchecked")
    void verify_all_database_tables() {
        var result = entityManager
            .createNativeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_TYPE = 'BASE TABLE' AND TABLE_SCHEMA = 'public'", String.class)
            .getResultList();
        assertThat(result).contains(CommonDatabase.TABLES);
    }

    @Test
    void verify_conversation_has_index_on_external_system_reference() {
        var result = entityManager
            .createNativeQuery("SELECT indexname FROM pg_indexes WHERE tablename = 'conversation' AND indexdef LIKE '%(external_system_reference)%'", String.class)
            .getResultList();
        assertThat(result).hasSize(1);
    }

}
