package no.difi.meldingsutveksling.databases;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import no.difi.meldingsutveksling.config.SqlServerStringParametersPostProcessor;
import no.difi.meldingsutveksling.status.ConversationRepository;
import no.difi.meldingsutveksling.status.MessageStatus;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MSSQLServerContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

@Disabled
@DataJpaTest(properties = {
        "spring.liquibase.enabled=true",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.id.db_structure_naming_strategy=legacy"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import(SqlServerStringParametersPostProcessor.class)
public class MSSQLDatabaseIT {

    // manually connect to running container, and log in with :
    // sqlcmd -S localhost,1433 -U sa -P 'changeiT123'
    // then run sql like : select * from conversation;

    private static final int CONVERSATION_ROWS = 200_000;
    private static final String KNOWN_MESSAGE_ID = "00000000-0000-0000-0000-000000000001";

    @Container
    @ServiceConnection
    static MSSQLServerContainer<?> mssqlServerContainer = new MSSQLServerContainer<>("mcr.microsoft.com/mssql/server:2022-CU20-ubuntu-22.04")
        .acceptLicense()
        .withPassword("changeiT123")
        .withInitScript("db/init.sql");

    private static boolean conversationsInserted;

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void verify_database_has_legacy_sequence() {
        var result = entityManager.createNativeQuery("SELECT next value FOR hibernate_sequence").getSingleResult();
        assertThat(result).isNotNull();
    }

    @Test
    void verify_database_is_correct_version() {
        var result = entityManager.createNativeQuery("SELECT @@VERSION").getSingleResult();
        assertThat(result.toString()).contains("Microsoft SQL Server");
    }

    @Test
    @SuppressWarnings("unchecked")
    void verify_all_database_tables() {
        var result = entityManager
            .createNativeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_TYPE = 'BASE TABLE' AND TABLE_SCHEMA = 'dbo'", String.class)
            .getResultList();
        assertThat(result).contains(CommonDatabase.TABLES);
    }

    @Test
    void verify_conversation_has_index_on_external_system_reference() {
        var result = entityManager
            .createNativeQuery("SELECT i.name FROM sys.indexes i JOIN sys.index_columns ic ON i.object_id = ic.object_id AND i.index_id = ic.index_id " +
                "JOIN sys.columns c ON ic.object_id = c.object_id AND ic.column_id = c.column_id " +
                "WHERE i.object_id = OBJECT_ID('conversation') AND c.name = 'external_system_reference'", String.class)
            .getResultList();
        assertThat(result).hasSize(1);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void find_by_message_id_uses_index_seek() throws SQLException {
        insertConversations();
        clearPlanCache();

        assertThat(conversationRepository.findByMessageId(KNOWN_MESSAGE_ID)).hasSize(1);

        var plan = cachedPlan("%conversation%message_id=@P0%");
        System.out.println("findByMessageId: " + plan);
        assertThat(plan.text()).contains("@P0 varchar");
        assertThat(plan.xml()).contains("PhysicalOp=\"Index Seek\"").doesNotContain("CONVERT_IMPLICIT(nvarchar");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void driver_default_sends_nvarchar_and_scans_varchar_index() throws SQLException {
        insertConversations();
        clearPlanCache();

        try (Connection connection = DriverManager.getConnection(mssqlServerContainer.getJdbcUrl(),
            mssqlServerContainer.getUsername(), mssqlServerContainer.getPassword());
             PreparedStatement ps = connection.prepareStatement("SELECT id FROM conversation WHERE message_id = ? /* driver-default */")) {
            ps.setString(1, KNOWN_MESSAGE_ID);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
            }
        }

        var plan = cachedPlan("%driver-default%");
        System.out.println("driver default: " + plan);
        assertThat(plan.text()).contains("@P0 nvarchar");
        assertThat(plan.xml()).contains("CONVERT_IMPLICIT(nvarchar").contains("PhysicalOp=\"Index Scan\"");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void lob_text_is_stored_as_with_driver_default() throws SQLException {
        // With sendStringParametersAsUnicode=false the driver itself replaces characters outside the database code
        // page with '?'. @Lob text (sbd, receipts) is still bound as nvarchar, so SQL Server converts it as before.
        String text = "Æøå € Šž Čáhcesuolu ŋŧđ ж 😀";
        try (Connection driverDefault = DriverManager.getConnection(mssqlServerContainer.getJdbcUrl(),
            mssqlServerContainer.getUsername(), mssqlServerContainer.getPassword());
             PreparedStatement ps = driverDefault.prepareStatement(
                 "INSERT INTO message_status (id, description, raw_receipt) VALUES (900000001, 'driver default', ?)")) {
            ps.setString(1, text);
            ps.executeUpdate();
        }
        var status = new MessageStatus();
        status.setDescription("hibernate");
        status.setRawReceipt(text);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> entityManager.persist(status));

        assertThat(rawReceipt("hibernate")).isEqualTo(rawReceipt("driver default"));
    }

    private String rawReceipt(String description) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement("SELECT raw_receipt FROM message_status WHERE description = ?")) {
            ps.setString(1, description);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return rs.getString(1);
            }
        }
    }

    private void insertConversations() throws SQLException {
        if (conversationsInserted) {
            return;
        }
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            connection.setAutoCommit(true);
            statement.execute("""
                INSERT INTO conversation (id, message_id, conversation_id, pollable, finished, direction, last_update)
                SELECT TOP (%d) 1000000 + ROW_NUMBER() OVER (ORDER BY (SELECT NULL)),
                       CONVERT(varchar(36), NEWID()), CONVERT(varchar(36), NEWID()), 0, 1, 0, SYSDATETIME()
                FROM sys.all_objects a CROSS JOIN sys.all_objects b
                """.formatted(CONVERSATION_ROWS));
            statement.execute("INSERT INTO conversation (id, message_id, conversation_id, pollable, finished, direction, last_update) " +
                "VALUES (1, '%s', '%s', 0, 1, 0, SYSDATETIME())".formatted(KNOWN_MESSAGE_ID, KNOWN_MESSAGE_ID));
            statement.execute("UPDATE STATISTICS conversation WITH FULLSCAN");
        }
        conversationsInserted = true;
    }

    private void clearPlanCache() throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DBCC FREEPROCCACHE");
        }
    }

    private CachedPlan cachedPlan(String textPattern) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement("""
                 SELECT st.text, qs.last_logical_reads, CAST(qp.query_plan AS nvarchar(max))
                 FROM sys.dm_exec_query_stats qs
                 CROSS APPLY sys.dm_exec_sql_text(qs.sql_handle) st
                 CROSS APPLY sys.dm_exec_query_plan(qs.plan_handle) qp
                 WHERE st.text LIKE ? AND st.text NOT LIKE '%dm_exec_query_stats%'
                 """)) {
            ps.setString(1, textPattern);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("cached plan for %s", textPattern).isTrue();
                return new CachedPlan(rs.getString(1), rs.getLong(2), rs.getString(3));
            }
        }
    }

    private record CachedPlan(String text, long logicalReads, String xml) {
        @Override
        public String toString() {
            return "text=[%s] logicalReads=%d seek=%b scan=%b convertImplicit=%b".formatted(text, logicalReads,
                xml.contains("PhysicalOp=\"Index Seek\""), xml.contains("Scan\""), xml.contains("CONVERT_IMPLICIT"));
        }
    }

}
