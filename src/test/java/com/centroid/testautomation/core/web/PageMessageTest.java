package com.centroid.testautomation.core.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PageMessageTest {

    @Test
    void readsOafMessageBoxesAndCodes() {
        PageMessage err = PageMessage.parse("Home\nError\nAPP-PO-14001: Requisition is invalid\nOK").orElseThrow();
        assertEquals("ERROR", err.severity());
        assertEquals("APP-PO-14001", err.code());
        PageMessage conf = PageMessage.parse("Confirmation\nRequisition 12345 was created").orElseThrow();
        assertEquals("CONFIRMATION", conf.severity());
        assertEquals("Requisition 12345 was created", conf.text());
        assertTrue(PageMessage.parse("Just a normal page").isEmpty());
    }
}
