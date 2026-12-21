package com.centroid.testautomation.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class ExpressionsTest {

    @BeforeEach
    void fixClock() {
        Expressions.useClock(Clock.fixed(Instant.parse("2026-12-21T10:30:00Z"), ZoneId.of("UTC")));
        CapturedValues.clearRun();
    }

    @AfterEach
    void reset() {
        Expressions.useClock(null);
        CapturedValues.clearRun();
        System.clearProperty("date.format");
    }

    private static String r(String text) {
        return CapturedValues.resolve(text);
    }

    @Test
    void datesUseTheDefaultFormatOrTheOneGiven() {
        assertEquals("21-Dec-2026", r("{today}"));
        assertEquals("22-Dec-2026", r("{today+1}"));
        assertEquals("14-Dec-2026", r("{today-7}"));
        assertEquals("21-Jan-2027", r("{today+1m}"));
        assertEquals("21-Dec-2027", r("{today+1y}"));
        assertEquals("28-Dec-2026", r("{today+2w-7}"));
        assertEquals("2026-12-22", r("{today+1:yyyy-MM-dd}"));
        assertEquals("10:30", r("{now:HH:mm}"));
        assertEquals("11:30", r("{now+1h:HH:mm}"));
        System.setProperty("date.format", "dd/MM/yyyy");
        assertEquals("22/12/2026", r("{today+1}"));
    }

    @Test
    void recordedDateFormatIsDetected() {
        assertEquals("dd-MMM-yyyy", Expressions.detectDateFormat("23-dec-2026").orElseThrow());
        assertEquals("yyyy-MM-dd", Expressions.detectDateFormat("2026-12-23").orElseThrow());
        assertEquals("MM/dd/yyyy", Expressions.detectDateFormat("12/23/2026").orElseThrow());
        assertEquals("dd-MMM-yyyy HH:mm:ss", Expressions.detectDateFormat("23-DEC-2026 14:05:00").orElseThrow());
        assertEquals(false, Expressions.detectDateFormat("PO-1234").isPresent());
        assertEquals(false, Expressions.detectDateFormat("12345").isPresent());
    }

    @Test
    void numbersAndVariables() {
        CapturedValues.record("req", "Number", "1000", "OAF", "");
        CapturedValues.record("fee", "Fee", "2.5", "OAF", "");
        assertEquals("1001", r("{req+1}"));
        assertEquals("2000", r("{req*2}"));
        assertEquals("997.5", r("{req-{fee}}"));
        assertEquals("501.25", r("{(req+fee)/2}"));
        assertEquals("001001", r("{req+1:000000}"));
        assertEquals("1,000.50", r("{req+0.5:#,##0.00}"));
        assertEquals("REQ-1001-A", r("REQ-{req+1}-A"));
        assertEquals("1000", r("{req}"));
    }

    @Test
    void aDateVariableKeepsItsFormat() {
        CapturedValues.record("needby", "Need-By", "23-dec-2026", "FORMS", "");
        assertEquals("24-Dec-2026", r("{needby+1}"));
        assertEquals("2027-01-23", r("{needby+1m:yyyy-MM-dd}"));
        assertEquals("2026-12-23", r("{needby:yyyy-MM-dd}"));
    }

    @Test
    void namesWithADashStillWork_andOtherBracesAreLeftAlone() {
        CapturedValues.record("a-b", "x", "7", "OAF", "");
        assertEquals("7", r("{a-b}"));
        assertEquals("{\"k\": 1} {some text}", r("{\"k\": 1} {some text}"));
    }

    @Test
    void problemsAreReportedClearly() {
        assertThrows(IllegalStateException.class, () -> r("{nothing+1}"));
        CapturedValues.record("word", "x", "abc", "OAF", "");
        assertThrows(IllegalArgumentException.class, () -> r("{word*2}"));
        assertThrows(IllegalArgumentException.class, () -> r("{today:notaformat}"));
        CapturedValues.record("zero", "x", "0", "OAF", "");
        assertThrows(IllegalArgumentException.class, () -> r("{5/zero}"));
    }
}
