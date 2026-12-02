package no.difi.meldingsutveksling.config;

import org.hibernate.boot.model.TypeContributions;
import org.hibernate.dialect.Dialect;
import org.hibernate.dialect.H2Dialect;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.dialect.SQLServerDialect;
import org.hibernate.engine.jdbc.spi.JdbcServices;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.type.SqlTypes;
import org.hibernate.type.descriptor.java.StringJavaType;
import org.hibernate.type.descriptor.jdbc.JdbcType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.PreparedStatement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SqlServerUnicodeClobTypeContributorTest {

    private final SqlServerUnicodeClobTypeContributor contributor = new SqlServerUnicodeClobTypeContributor();

    @Test
    void contributes_unicode_clob_for_sql_server() {
        var typeContributions = mock(TypeContributions.class);

        contributor.contribute(typeContributions, serviceRegistry(new SQLServerDialect()));

        verify(typeContributions).contributeJdbcType(SqlServerUnicodeClobTypeContributor.UnicodeClobJdbcType.INSTANCE);
    }

    @ParameterizedTest
    @ValueSource(classes = {PostgreSQLDialect.class, H2Dialect.class})
    void contributes_nothing_for_other_databases(Class<? extends Dialect> dialect) throws Exception {
        var typeContributions = mock(TypeContributions.class);

        contributor.contribute(typeContributions, serviceRegistry(dialect.getConstructor().newInstance()));

        verify(typeContributions, never()).contributeJdbcType(any(JdbcType.class));
    }

    @Test
    void keeps_clob_ddl_type_and_binds_with_set_nstring() throws Exception {
        var jdbcType = SqlServerUnicodeClobTypeContributor.UnicodeClobJdbcType.INSTANCE;
        var statement = mock(PreparedStatement.class);

        jdbcType.getBinder(StringJavaType.INSTANCE).bind(statement, "Čáhcesuolu", 1, null);

        assertThat(jdbcType.getDdlTypeCode()).isEqualTo(SqlTypes.CLOB);
        verify(statement).setNString(1, "Čáhcesuolu");
    }

    private static ServiceRegistry serviceRegistry(Dialect dialect) {
        var jdbcServices = mock(JdbcServices.class);
        when(jdbcServices.getDialect()).thenReturn(dialect);
        var serviceRegistry = mock(ServiceRegistry.class);
        when(serviceRegistry.requireService(JdbcServices.class)).thenReturn(jdbcServices);
        return serviceRegistry;
    }

}
