package no.difi.meldingsutveksling.config;

import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Microsoft SQL Server JDBC-driveren sender som standard alle strengparametre som {@code nvarchar}
 * ({@code sendStringParametersAsUnicode=true}). Tabellene våre har {@code varchar}-kolonner, og med en
 * SQL-kollasjon som {@code SQL_Latin1_General_CP1_CI_AS} må SQL Server da konvertere kolonnen
 * (CONVERT_IMPLICIT), slik at oppslag på f.eks. {@code message_id} blir indeksskann istedenfor indeksoppslag.
 * <p>
 * For {@code jdbc:sqlserver:}-URL-er settes derfor {@code sendStringParametersAsUnicode=false}, med mindre
 * egenskapen allerede er satt i URL-en eller i {@code spring.datasource.hikari.data-source-properties}.
 * Tekst i {@code @Lob}-felt bindes fortsatt som Unicode, se {@link SqlServerUnicodeClobTypeContributor}.
 */
@Slf4j
@Component
public class SqlServerStringParametersPostProcessor implements BeanPostProcessor {

    static final String SEND_STRING_PARAMETERS_AS_UNICODE = "sendStringParametersAsUnicode";
    private static final String SQLSERVER_URL_PREFIX = "jdbc:sqlserver:";

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof HikariDataSource dataSource && isSqlServer(dataSource) && !isConfigured(dataSource)) {
            dataSource.addDataSourceProperty(SEND_STRING_PARAMETERS_AS_UNICODE, "false");
            log.info("MS SQL Server: setter {}=false slik at strengparametre sendes som varchar og varchar-indekser kan brukes. " +
                "Sett {}=true i JDBC-URL-en for å overstyre.", SEND_STRING_PARAMETERS_AS_UNICODE, SEND_STRING_PARAMETERS_AS_UNICODE);
        }
        return bean;
    }

    private static boolean isSqlServer(HikariDataSource dataSource) {
        String url = dataSource.getJdbcUrl();
        return url != null && url.regionMatches(true, 0, SQLSERVER_URL_PREFIX, 0, SQLSERVER_URL_PREFIX.length());
    }

    private static boolean isConfigured(HikariDataSource dataSource) {
        String property = SEND_STRING_PARAMETERS_AS_UNICODE.toLowerCase(Locale.ROOT);
        return dataSource.getJdbcUrl().toLowerCase(Locale.ROOT).contains(property)
            || dataSource.getDataSourceProperties().stringPropertyNames().stream()
            .anyMatch(name -> name.equalsIgnoreCase(SEND_STRING_PARAMETERS_AS_UNICODE));
    }

}
