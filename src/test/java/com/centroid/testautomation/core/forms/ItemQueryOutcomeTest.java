package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class ItemQueryOutcomeTest {

    @ParameterizedTest(name = "[{index}] {0} -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            Item Required AS18947 Description Sentinel Standard | AS18947 | FOUND
            as18947 shown                                       | AS18947 | FOUND
            FRM-40350: Query caused no records to be retrieved  | NOPE1   | NOT_FOUND
            Item NOPE1 Query caused no records to be retrieved  | NOPE1   | NOT_FOUND
            FRM-41830: List of Values contains no entries       | X       | ERROR
            ORA-01017: invalid username/password                | X       | ERROR
            APP-FND-01234 something broke                       | X       | ERROR
            some unrelated screen text                          | AS18947 | UNKNOWN
            ''                                                  | AS18947 | UNKNOWN
            """)
    void classifiesVisibleText(String text, String item, ItemQueryOutcome expected) {
        assertEquals(expected, ItemQueryOutcome.classify(text, item));
    }

    @Test
    void nullTextIsUnknown() {
        assertEquals(ItemQueryOutcome.UNKNOWN, ItemQueryOutcome.classify(null, "A"));
    }

    @ParameterizedTest
    @CsvSource({"found,FOUND", "Found,FOUND", "exists,FOUND", "not found,NOT_FOUND", "not_found,NOT_FOUND",
            "missing,NOT_FOUND"})
    void parsesExpectedColumn(String column, ItemQueryOutcome expected) {
        assertEquals(expected, ItemQueryOutcome.expected(column));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "maybe", "error"})
    void rejectsUnknownExpectedValue(String column) {
        assertThrows(IllegalArgumentException.class, () -> ItemQueryOutcome.expected(column));
    }
}
