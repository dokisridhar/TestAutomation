package com.centroid.testautomation.pages.web.ebs;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import java.util.List;

public class OafLoginPageTest {

    @Test
    public void oafMenuPathScopesNestedLinksAndEscapesQuotes() {
        String locator = OafLoginPage.menuPath(List.of("System Administrator", "Profile", "System"));
        assertEquals(
                "xpath=(//a[normalize-space(.)='System Administrator'])[1]"
                        + "/following::a[normalize-space(.)='Profile'][1]"
                        + "/following::a[normalize-space(.)='System'][1]",
                locator);

        assertEquals("\"O'Brien\"", OafLoginPage.xpathLiteral("O'Brien"));
        assertEquals("concat('Say \"O', \"'\", 'Brien\"')", OafLoginPage.xpathLiteral("Say \"O'Brien\""));
    }
}
