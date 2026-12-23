package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class NavigatorMenuTest {

    private static List<FormsSnapshot.Element> rows(String... labels) {
        List<FormsSnapshot.Element> out = new ArrayList<>();
        for (String label : labels) {
            out.add(new FormsSnapshot.Element("ROW", "Navigator - X", label, "", 0, out.size() * 21, 404, 21, true, false, "VTList"));
        }
        return out;
    }

    private final List<FormsSnapshot.Element> menu = rows("+  Buyer Work Center", "    Item Search", "-  Requisitions",
            "       Requisition Summary", "       Requisitions", "+  Purchase Orders", "    AutoCreate");

    @Test
    void findsTopLevelAndNestedEntries() {
        assertEquals(6 * 21, NavigatorMenu.find(menu, NavigatorMenu.path("AutoCreate")).orElseThrow().y());
        assertEquals(4 * 21, NavigatorMenu.find(menu, NavigatorMenu.path("Requisitions>Requisitions")).orElseThrow().y());
        assertEquals(2 * 21, NavigatorMenu.find(menu, NavigatorMenu.path("Requisitions")).orElseThrow().y());
    }

    @Test
    void doesNotLookInsideAClosedOrAnotherFolder() {
        assertTrue(NavigatorMenu.find(menu, NavigatorMenu.path("Purchase Orders -> Requisitions")).isEmpty());
        assertTrue(NavigatorMenu.find(menu, NavigatorMenu.path("Requisition Summary")).isEmpty());
    }
}
