package com.centroid.testautomation.pages.web;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class GenericWebPageTest {

    private static final String PAGE = "<table>"
            + "<tr><td>Item Instance</td><td><input id='instance'/></td></tr>"
            + "<tr><td><span>Item</span></td><td> </td><td><input type='hidden' id='h'/><input id='item'/></td></tr>"
            + "<tr><td>Lot Number</td><td>L1</td></tr>"
            + "<tr><td>Status</td><td><input id='status'/></td></tr></table>";

    private static String found(String label) throws Exception {
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(PAGE.getBytes(StandardCharsets.UTF_8)));
        for (String locator : GenericWebPage.fieldLocators(label)) {
            Element e = (Element) XPathFactory.newInstance().newXPath()
                    .evaluate(locator.substring("xpath=".length()), doc, XPathConstants.NODE);
            if (e != null) {
                return e.getAttribute("id");
            }
        }
        return null;
    }

    @Test
    void findsTheControlInTheCellNextToAPlainTextLabel() throws Exception {
        assertEquals("item", found("Item"));
        assertEquals("instance", found("Item Instance"));
    }

    @Test
    void doesNotBorrowAnotherFieldsControl() throws Exception {
        assertNull(found("Lot Number"));
    }
}
