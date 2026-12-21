package com.centroid.testautomation.pages.web.ebs;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import java.util.List;
import org.openqa.selenium.By;

public class OafLoginPageTest {

    @Test
    public void oafMenuPathScopesNestedLinksAndEscapesQuotes() {
        By locator = OafLoginPage.menuPath(List.of("System Administrator", "Profile", "System"));
        assertEquals(
                "By.xpath: (//a[normalize-space(.)='System Administrator'])[1]"
                        + "/following::a[normalize-space(.)='Profile'][1]"
                        + "/following::a[normalize-space(.)='System'][1]",
                locator.toString());

        assertEquals("\"O'Brien\"", OafLoginPage.xpathLiteral("O'Brien"));
        assertEquals("concat('Say \"O', \"'\", 'Brien\"')", OafLoginPage.xpathLiteral("Say \"O'Brien\""));
    }
}
