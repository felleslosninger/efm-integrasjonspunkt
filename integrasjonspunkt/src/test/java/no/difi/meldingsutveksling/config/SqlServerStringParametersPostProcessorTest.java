package no.difi.meldingsutveksling.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class SqlServerStringParametersPostProcessorTest {

    private final SqlServerStringParametersPostProcessor postProcessor = new SqlServerStringParametersPostProcessor();

    @ParameterizedTest
    @ValueSource(strings = {"jdbc:sqlserver://localhost:1433;encrypt=false", "JDBC:SQLSERVER://localhost;databaseName=ip"})
    void sets_send_string_parameters_as_unicode_false_for_sql_server(String url) {
        var dataSource = dataSource(url);

        postProcessor.postProcessAfterInitialization(dataSource, "dataSource");

        assertThat(dataSource.getDataSourceProperties()).containsEntry("sendStringParametersAsUnicode", "false");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "jdbc:sqlserver://localhost:1433;sendStringParametersAsUnicode=true",
        "jdbc:sqlserver://localhost:1433;SENDSTRINGPARAMETERSASUNICODE=true"
    })
    void keeps_value_from_jdbc_url(String url) {
        var dataSource = dataSource(url);

        postProcessor.postProcessAfterInitialization(dataSource, "dataSource");

        assertThat(dataSource.getDataSourceProperties()).isEmpty();
    }

    @Test
    void keeps_value_from_data_source_properties() {
        var dataSource = dataSource("jdbc:sqlserver://localhost:1433");
        dataSource.addDataSourceProperty("sendStringParametersAsUnicode", "true");

        postProcessor.postProcessAfterInitialization(dataSource, "dataSource");

        assertThat(dataSource.getDataSourceProperties()).containsOnlyKeys("sendStringParametersAsUnicode")
            .containsEntry("sendStringParametersAsUnicode", "true");
    }

    @ParameterizedTest
    @ValueSource(strings = {"jdbc:postgresql://localhost/ip", "jdbc:h2:mem:ip", "jdbc:mariadb://localhost/ip", "jdbc:mysql://localhost/ip"})
    void ignores_other_databases(String url) {
        var dataSource = dataSource(url);

        postProcessor.postProcessAfterInitialization(dataSource, "dataSource");

        assertThat(dataSource.getDataSourceProperties()).isEmpty();
    }

    @Test
    void ignores_other_beans() {
        Object bean = "jdbc:sqlserver://localhost:1433";

        assertThat(postProcessor.postProcessAfterInitialization(bean, "bean")).isSameAs(bean);
    }

    private static HikariDataSource dataSource(String url) {
        var dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        return dataSource;
    }

}
