package no.difi.meldingsutveksling;


import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class DateTimeUtilTest {

    @Test
    public void testAtStartOfDay() {
        assertEquals(DateTimeUtil.atStartOfDay(DateTimeUtil.toXMLGregorianCalendar("2019-03-12")).toString(), "2019-03-12T00:00:00");
        assertEquals(DateTimeUtil.atStartOfDay(DateTimeUtil.toXMLGregorianCalendar("2019-05-01")).toString(), "2019-05-01T00:00:00");
        assertEquals(DateTimeUtil.atStartOfDay(DateTimeUtil.toXMLGregorianCalendar("2019-05-01+02:00")).toString(), "2019-05-01T00:00:00+02:00");
    }

    @Test
    public void testNegativeValues() {
        assertEquals("0001-01-01T01:00:00.000+01:00", DateTimeUtil.toXMLGregorianCalendar(Long.parseLong("-62135769600000")).toString());
        assertEquals("0001-01-01T01:00:00.000+01:00", DateTimeUtil.toXMLGregorianCalendar(Long.parseLong("-62177289687000")).toString());
    }

    @Test
    public void testStringToXMLGregorianCalendar() {
        assertEquals(DateTimeUtil.toXMLGregorianCalendar("2019-03-12").toString(), "2019-03-12");
        assertEquals(DateTimeUtil.toXMLGregorianCalendar("2019-03-12Z").toString(), "2019-03-12Z");
        assertEquals(DateTimeUtil.toXMLGregorianCalendar("2019-03-12+01:00").toString(), "2019-03-12+01:00");
        assertEquals(DateTimeUtil.toXMLGregorianCalendar("2019-03-12T15:31:24.123").toString(), "2019-03-12T15:31:24.123");
        assertEquals(DateTimeUtil.toXMLGregorianCalendar("2019-05-01T15:31:24.123").toString(), "2019-05-01T15:31:24.123");
        assertEquals(DateTimeUtil.toXMLGregorianCalendar("2019-03-12T15:31:24.123+01:00").toString(), "2019-03-12T15:31:24.123+01:00");
    }

    @Test
    public void testMillisInWinterIsOsloTimeWithMillis() {
        assertEquals("2016-03-21T00:00:00.123+01:00", DateTimeUtil.toXMLGregorianCalendar(1458514800123L).toString());
    }

    @Test
    public void testMillisInSummerIsOsloSummerTime() {
        assertEquals("2016-07-01T02:00:00.000+02:00", DateTimeUtil.toXMLGregorianCalendar(1467331200000L).toString());
    }

    @Test
    public void testMillisAtAndBeforeYearOneAreClampedToYearOne() {
        assertEquals("0001-01-01T01:00:00.000+01:00", DateTimeUtil.toXMLGregorianCalendar(-62135596800000L).toString());
        assertEquals("0001-01-01T01:00:00.000+01:00", DateTimeUtil.toXMLGregorianCalendar(-62135596800001L).toString());
        assertEquals("0001-01-01T01:00:00.001+01:00", DateTimeUtil.toXMLGregorianCalendar(-62135596799999L).toString());
    }

    @Test
    public void testMillisBefore1895UsesLegacyOffsetNotLocalMeanTime() {
        long millis = Instant.parse("1890-06-01T12:00:00Z").toEpochMilli();
        assertEquals("1890-06-01T13:00:00.000+01:00", DateTimeUtil.toXMLGregorianCalendar(millis).toString());
    }

    @Test
    public void testOffsetDateTimeToXMLGregorianCalendarKeepsOffsetAndTruncatesToMillis() {
        OffsetDateTime in = OffsetDateTime.parse("2019-03-12T15:31:24.123456789+05:00");
        assertEquals("2019-03-12T15:31:24.123+05:00", DateTimeUtil.toXMLGregorianCalendar(in).toString());
    }

    @Test
    public void testNullOffsetDateTimeToXMLGregorianCalendar() {
        assertNull(DateTimeUtil.toXMLGregorianCalendar((OffsetDateTime) null));
    }

    @Test
    public void testXMLGregorianCalendarToOffsetDateTime() {
        assertEquals(OffsetDateTime.parse("2019-03-12T00:00+05:00"),
                DateTimeUtil.toOffsetDateTime(DateTimeUtil.toXMLGregorianCalendar("2019-03-12+05:00")));
        assertEquals(OffsetDateTime.parse("2019-03-12T10:00:00.123Z"),
                DateTimeUtil.toOffsetDateTime(DateTimeUtil.toXMLGregorianCalendar("2019-03-12T10:00:00.123456789Z")));
    }
}
