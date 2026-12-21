package no.difi.meldingsutveksling.jpa;

import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import org.hibernate.type.descriptor.WrapperOptions;
import org.hibernate.type.descriptor.java.AbstractClassJavaType;
import org.hibernate.type.descriptor.java.MutableMutabilityPlan;

import java.util.Objects;

/**
 * Lets Hibernate compare {@link StandardBusinessDocument}s by their JSON, the form they are stored in by
 * {@link StandardBusinessDocumentConverter}.
 * <p>
 * Parts of a StandardBusinessDocument have no equals: the business messages in {@code any}, and Scope. With the
 * default comparison (equals) a document read from the database was never equal to Hibernate's copy of it, so every
 * entity holding one was written back on commit of any read-write transaction that loaded it.
 * <p>
 * Comparing the JSON needs it to come out the same for the copy. The ObjectMapper therefore reads sets as
 * LinkedHashSet (see JacksonConfig), since the order of a HashSet of such elements differs in each copy.
 */
public class StandardBusinessDocumentJavaType extends AbstractClassJavaType<StandardBusinessDocument> {

    private static final StandardBusinessDocumentConverter CONVERTER = new StandardBusinessDocumentConverter();

    public StandardBusinessDocumentJavaType() {
        super(StandardBusinessDocument.class, new MutableMutabilityPlan<>() {
            @Override
            protected StandardBusinessDocument deepCopyNotNull(StandardBusinessDocument value) {
                return CONVERTER.convertToEntityAttribute(CONVERTER.convertToDatabaseColumn(value));
            }
        });
    }

    @Override
    public boolean areEqual(StandardBusinessDocument one, StandardBusinessDocument another) {
        if (one == another) {
            return true;
        }
        if (one == null || another == null) {
            return false;
        }
        return Objects.equals(CONVERTER.convertToDatabaseColumn(one), CONVERTER.convertToDatabaseColumn(another));
    }

    @Override
    public int extractHashCode(StandardBusinessDocument value) {
        return Objects.hashCode(CONVERTER.convertToDatabaseColumn(value));
    }

    @Override
    public String toString(StandardBusinessDocument value) {
        return CONVERTER.convertToDatabaseColumn(value);
    }

    @Override
    public StandardBusinessDocument fromString(CharSequence string) {
        return string == null ? null : CONVERTER.convertToEntityAttribute(string.toString());
    }

    @Override
    @SuppressWarnings("unchecked")
    public <X> X unwrap(StandardBusinessDocument value, Class<X> type, WrapperOptions options) {
        if (value == null) {
            return null;
        }
        if (type.isInstance(value)) {
            return (X) value;
        }
        if (String.class.equals(type)) {
            return (X) CONVERTER.convertToDatabaseColumn(value);
        }
        throw unknownUnwrap(type);
    }

    @Override
    public <X> StandardBusinessDocument wrap(X value, WrapperOptions options) {
        if (value == null) {
            return null;
        }
        if (value instanceof StandardBusinessDocument sbd) {
            return sbd;
        }
        if (value instanceof CharSequence json) {
            return CONVERTER.convertToEntityAttribute(json.toString());
        }
        throw unknownWrap(value.getClass());
    }
}
