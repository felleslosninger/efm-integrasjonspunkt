package no.difi.meldingsutveksling.validation;

import org.h2.api.ErrorCode;
import org.h2.jdbc.JdbcException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;

import java.sql.SQLException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces the long chain of bean creation errors with a short explanation when the
 * integrasjonspunkt fails to start because the H2 database file is locked by another process.
 * <p>
 * This is typically another integrasjonspunkt that still runs against the same database file, e.g. the
 * previous version when KOSMOS could not stop it before starting a new version.
 */
public class H2DatabaseInUseFailureAnalyzer implements FailureAnalyzer {

    // Database may be already in use: "/path/integrasjonspunkt.mv.db". Possible solutions: ...
    // With other lock modes the quotes hold a reason instead, e.g. "Locked by another process: /path/integrasjonspunkt.lock.db"
    private static final Pattern QUOTED = Pattern.compile("\"([^\"]+)\"");

    @Override
    public FailureAnalysis analyze(Throwable failure) {
        return findDatabaseInUse(failure)
                .map(e -> new FailureAnalysis(
                        "Could not start because the H2 database %s is in use by another process. An H2 database file can only be opened by one process at a time."
                                .formatted(describeDatabase(e.jdbcException().getOriginalMessage())),
                        "Stop the other process that uses the database and start the integrasjonspunkt again. " +
                                "This is usually another integrasjonspunkt that is still running against the same database " +
                                "(difi.datasource.url), for instance the previous version after an upgrade, but it can also be " +
                                "another program that has the database file open, such as a database tool. " +
                                "If KOSMOS upgrades the integrasjonspunkt, use KOSMOS 5.0.0 or later, which stops the running version " +
                                "before it starts a new one. KOSMOS can only stop a version it has started itself, so the first time " +
                                "after KOSMOS has been upgraded, the running integrasjonspunkt must be stopped manually.",
                        e.exception()))
                .orElse(null);
    }

    private static String describeDatabase(String message) {
        Optional<String> quoted = Optional.ofNullable(message)
                .map(QUOTED::matcher)
                .filter(Matcher::find)
                .map(m -> m.group(1));
        if (quoted.filter(q -> q.endsWith(".mv.db")).isPresent()) {
            return quoted.get();
        }
        return quoted.map(reason -> "(difi.datasource.url, H2 says: " + reason + ")").orElse("(difi.datasource.url)");
    }

    private static Optional<DatabaseInUse> findDatabaseInUse(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException e && t instanceof JdbcException jdbcException
                    && e.getErrorCode() == ErrorCode.DATABASE_ALREADY_OPEN_1) {
                return Optional.of(new DatabaseInUse(e, jdbcException));
            }
        }
        return Optional.empty();
    }

    private record DatabaseInUse(SQLException exception, JdbcException jdbcException) {
    }
}
