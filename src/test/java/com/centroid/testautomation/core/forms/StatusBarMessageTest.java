package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class StatusBarMessageTest {

    @Test
    void parsesNoRecordsMessageWithRecordCounter() {
        StatusBarMessage m = StatusBarMessage.parse(
                "FRM-40350: Query caused no records to be retrieved\nRecord: 1/1 List of Valu... <OSC>").orElseThrow();
        assertEquals("FRM-40350", m.code());
        assertEquals("Query caused no records to be retrieved", m.text());
        assertEquals("1/1", m.record());
        assertTrue(m.noRecords());
    }

    @Test
    void otherErrorCodesAreWarningsButNotNoRecords() {
        StatusBarMessage m = StatusBarMessage.parse("APP-FND-01234: something broke").orElseThrow();
        assertEquals("APP-FND-01234", m.code());
        assertFalse(m.noRecords());
    }

    @Test
    void recordCounterAloneIsNotAWarning() {
        assertTrue(StatusBarMessage.parse("Record: 1/1 List of Values").isEmpty());
        assertTrue(StatusBarMessage.parse("").isEmpty());
        assertTrue(StatusBarMessage.parse(null).isEmpty());
    }

    @Test
    void severityDistinguishesNoDataProgressAndErrors() {
        assertEquals(StatusBarMessage.Severity.NO_DATA, StatusBarMessage.parse("FRM-40350: Query caused no records to be retrieved").orElseThrow().severity());
        assertEquals(StatusBarMessage.Severity.INFO, StatusBarMessage.parse("FRM-40400: Transaction complete: 1 records applied and saved").orElseThrow().severity());
        assertEquals(StatusBarMessage.Severity.ERROR, StatusBarMessage.parse("FRM-41830: List of Values contains no entries").orElseThrow().severity());
        assertEquals(StatusBarMessage.Severity.ERROR, StatusBarMessage.parse("ORA-01403: no data found").orElseThrow().severity());
    }
}
