package no.difi.meldingsutveksling;

import com.google.common.base.Strings;
import lombok.experimental.UtilityClass;
import no.difi.meldingsutveksling.domain.MeldingsUtvekslingRuntimeException;

import javax.xml.datatype.DatatypeConfigurationException;
import javax.xml.datatype.DatatypeFactory;
import javax.xml.datatype.XMLGregorianCalendar;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.GregorianCalendar;

@UtilityClass
public class DateTimeUtil {

    public static final ZoneId DEFAULT_ZONE_ID = ZoneId.of("Europe/Oslo");

    public static OffsetDateTime toOffsetDateTime(LocalDateTime localDateTime) {
        return OffsetDateTime.ofInstant(localDateTime.atZone(DEFAULT_ZONE_ID).toInstant(), DEFAULT_ZONE_ID);
    }

    public static OffsetDateTime toOffsetDateTime(XMLGregorianCalendar xmlCal) {
        if (xmlCal == null) {
            return null;
        }

        GregorianCalendar gregorianCalendar = xmlCal.toGregorianCalendar();
        ZonedDateTime zonedDateTime = gregorianCalendar.toZonedDateTime();
        return zonedDateTime.toOffsetDateTime();
    }

    public static XMLGregorianCalendar atStartOfDay(XMLGregorianCalendar in) {
        if (in == null) {
            return null;
        }

        XMLGregorianCalendar out = (XMLGregorianCalendar) in.clone();
        out.setTime(0, 0, 0, null);
        return out;
    }

    public static XMLGregorianCalendar toXMLGregorianCalendar(String in) {
        if (Strings.isNullOrEmpty(in)) {
            return null;
        }

        try {
            return DatatypeFactory.newInstance().newXMLGregorianCalendar(in);
        } catch (DatatypeConfigurationException e) {
            throw new MeldingsUtvekslingRuntimeException("Could not convert '%s' to XMLGregorianCalendar".formatted(in), e);
        }
    }

    public static XMLGregorianCalendar toXMLGregorianCalendar(long millis) {
        if (millis < BugfixXsdYearZeroOrBefore.REPLACEMENT_MILLIS) {
            return toXMLGregorianCalendar(toZonedDateTime(BugfixXsdYearZeroOrBefore.REPLACEMENT_MILLIS));
        }
        return toXMLGregorianCalendar(toZonedDateTime(millis));
    }

    private static class BugfixXsdYearZeroOrBefore {
        public static long REPLACEMENT_MILLIS = -62135596800000L;
    }

    private static ZonedDateTime toZonedDateTime(long millis) {
        return Instant.ofEpochMilli(millis).atZone(DEFAULT_ZONE_ID);
    }

    public static XMLGregorianCalendar toXMLGregorianCalendar(OffsetDateTime in) {
        return in != null ? toXMLGregorianCalendar(in.toZonedDateTime()) : null;
    }

    /**
     * Goes through GregorianCalendar on purpose: it gives exactly three fraction digits, and Oslo's +01:00 before
     * 1895, where java.time gives the local mean time offset +00:53:28, which XMLGregorianCalendar cannot hold.
     */
    private static XMLGregorianCalendar toXMLGregorianCalendar(ZonedDateTime in) {
        if (in == null) {
            return null;
        }

        try {
            return DatatypeFactory.newInstance().newXMLGregorianCalendar(GregorianCalendar.from(in));
        } catch (DatatypeConfigurationException e) {
            throw new MeldingsUtvekslingRuntimeException(e);
        }
    }

    public static String toString(XMLGregorianCalendar in) {
        return in != null ? in.toString() : null;
    }
}
