package no.difi.meldingsutveksling.validation;

import org.h2.api.ErrorCode;
import org.h2.message.DbException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class H2DatabaseInUseFailureAnalyzerTest {

    private final H2DatabaseInUseFailureAnalyzer analyzer = new H2DatabaseInUseFailureAnalyzer();

    @TempDir
    Path dir;

    @Test
    void databaseLockedByAnotherProcess() throws Exception {
        String url = "jdbc:h2:file:" + dir.resolve("integrasjonspunkt").toAbsolutePath();
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement s = c.createStatement()) {
            s.execute("CREATE TABLE t (id INT)");
        }
        Path databaseFile = dir.resolve("integrasjonspunkt.mv.db");

        Throwable failure;
        // H2 fails to lock the file and reports the database as in use, as when another integrasjonspunkt holds the lock
        // (a lock held in the same JVM takes another path inside H2, but ends in the same error)
        try (FileChannel channel = FileChannel.open(databaseFile, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock()) {
            failure = catchThrowable(() -> DriverManager.getConnection(url, "sa", "").close());
        }

        assertThat(failure).as("H2 refuses to open the locked file").isInstanceOf(SQLException.class);
        // wrapped the way Spring wraps it when Liquibase fails during startup
        FailureAnalysis analysis = analyzer.analyze(new BeanCreationException("entityManagerFactory",
                "Failed to initialize dependency 'liquibase'", new BeanCreationException("liquibase", failure.getMessage(), failure)));

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
                // H2 reports the real path, with / also on Windows
                .startsWith("Could not start because the H2 database " + databaseFile.toRealPath().toString().replace('\\', '/')
                        + " is in use by another process.");
        assertThat(analysis.getAction())
                .contains("Stop the other process")
                .contains("difi.datasource.url")
                .contains("KOSMOS 5.0.0");
        assertThat(analysis.getCause()).isSameAs(failure);
    }

    @Test
    void otherLockModeGivesTheReasonInsteadOfAFile() {
        // with FILE_LOCK=FILE H2 reports the lock file and the reason, not the database file
        SQLException failure = DbException.get(ErrorCode.DATABASE_ALREADY_OPEN_1,
                "Locked by another process: /u01/app/integrasjonspunkt.lock.db").getSQLException();

        FailureAnalysis analysis = analyzer.analyze(new BeanCreationException("liquibase", "failed", failure));

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription()).startsWith("Could not start because the H2 database (difi.datasource.url, " +
                "H2 says: Locked by another process: /u01/app/integrasjonspunkt.lock.db) is in use by another process.");
    }

    @Test
    void otherDatabaseErrorsAreNotAnalyzed() throws Exception {
        String url = "jdbc:h2:file:" + dir.resolve("other").toAbsolutePath();
        DriverManager.getConnection(url, "sa", "secret").close();

        Throwable wrongPassword = catchThrowable(() -> DriverManager.getConnection(url, "sa", "wrong").close());

        assertThat(wrongPassword).isInstanceOf(SQLException.class);
        assertThat(analyzer.analyze(new BeanCreationException("liquibase", "failed", wrongPassword))).isNull();
    }

    @Test
    void sqlExceptionsFromOtherDatabasesAreNotAnalyzed() {
        // same error code as H2 uses for a database in use, but not thrown by H2
        SQLException other = new SQLException("in use", "90020", 90020);

        assertThat(analyzer.analyze(new BeanCreationException("liquibase", "failed", other))).isNull();
    }

    @Test
    void otherFailuresAreNotAnalyzed() {
        assertThat(analyzer.analyze(new BeanCreationException("bean", new IllegalStateException("something else")))).isNull();
    }

    @Test
    void isRegistered() throws Exception {
        String registered = PropertiesLoaderUtils.loadProperties(new ClassPathResource("META-INF/spring.factories"))
                .getProperty("org.springframework.boot.diagnostics.FailureAnalyzer");

        assertThat(Arrays.stream(registered.split(",")).map(String::trim))
                .contains(H2DatabaseInUseFailureAnalyzer.class.getName());
    }
}
