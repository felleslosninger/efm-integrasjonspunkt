package no.difi.meldingsutveksling.config;

import org.hibernate.boot.model.TypeContributions;
import org.hibernate.boot.model.TypeContributor;
import org.hibernate.dialect.SQLServerDialect;
import org.hibernate.engine.jdbc.spi.JdbcServices;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.type.descriptor.WrapperOptions;
import org.hibernate.type.descriptor.java.JavaType;
import org.hibernate.type.descriptor.jdbc.BasicBinder;
import org.hibernate.type.descriptor.jdbc.ClobJdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * På MS SQL Server settes {@code sendStringParametersAsUnicode=false} (se {@link SqlServerStringParametersPostProcessor}),
 * slik at oppslag på {@code varchar}-kolonner kan bruke indeks. Da konverterer driveren tekst til databasens tegnsett
 * før sending, og tegn som mangler der (f.eks. samiske {@code č đ ŋ ŧ} i en {@code SQL_Latin1_General_CP1_CI_AS}-database)
 * blir {@code ?}.
 * <p>
 * Tekst i {@code @Lob}-felt (meldingsinnholdet i {@code sbd} og kvitteringer) bindes derfor fortsatt som Unicode med
 * {@code setNString}, slik at SQL Server selv konverterer som før. Kolonnetypen er uendret ({@code varchar(max)}).
 * Det søkes ikke på disse kolonnene, så indeksbruk påvirkes ikke.
 */
public class SqlServerUnicodeClobTypeContributor implements TypeContributor {

    @Override
    public void contribute(TypeContributions typeContributions, ServiceRegistry serviceRegistry) {
        if (serviceRegistry.requireService(JdbcServices.class).getDialect() instanceof SQLServerDialect) {
            typeContributions.contributeJdbcType(UnicodeClobJdbcType.INSTANCE);
        }
    }

    static class UnicodeClobJdbcType extends ClobJdbcType {

        static final UnicodeClobJdbcType INSTANCE = new UnicodeClobJdbcType();

        @Override
        public String toString() {
            return "ClobTypeDescriptor(NSTRING_BINDING)";
        }

        @Override
        public Class<?> getPreferredJavaTypeClass(WrapperOptions options) {
            return String.class;
        }

        @Override
        protected <X> BasicBinder<X> getClobBinder(JavaType<X> javaType) {
            return new BasicBinder<>(javaType, this) {
                @Override
                protected void doBind(PreparedStatement st, X value, int index, WrapperOptions options) throws SQLException {
                    st.setNString(index, javaType.unwrap(value, String.class, options));
                }

                @Override
                protected void doBind(CallableStatement st, X value, String name, WrapperOptions options) throws SQLException {
                    st.setNString(name, javaType.unwrap(value, String.class, options));
                }
            };
        }
    }

}
