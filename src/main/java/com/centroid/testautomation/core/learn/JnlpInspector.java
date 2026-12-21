package com.centroid.testautomation.core.learn;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URISyntaxException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Reads what a JNLP descriptor says about the client it needs. A downloaded launcher file is untrusted input,
 * so DOCTYPE and external entities are disabled. Nothing from the file other than these facts is kept (no URLs
 * with query strings, no arguments, which can hold session tokens).
 */
public final class JnlpInspector {

    /** Facts about the required client. Any field may be empty when the JNLP does not say. */
    public record JnlpInfo(String host, String j2seVersion, String javaVmArgs, String mainClass, int jarCount,
                           boolean offlineAllowed) {
        public static JnlpInfo empty() {
            return new JnlpInfo("", "", "", "", 0, false);
        }
    }

    private JnlpInspector() {
    }

    public static JnlpInfo inspect(String jnlpXml) {
        if (jnlpXml == null || jnlpXml.isBlank()) {
            return JnlpInfo.empty();
        }
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());
            Document doc = b.parse(new InputSource(new StringReader(jnlpXml)));
            Element root = doc.getDocumentElement();
            if (root == null || !"jnlp".equals(root.getTagName())) {
                return JnlpInfo.empty();
            }
            String host = hostOf(root.getAttribute("codebase"));
            Element j2se = firstElement(doc, "j2se");
            Element app = firstElement(doc, "application-desc");
            return new JnlpInfo(host,
                    j2se == null ? "" : j2se.getAttribute("version"),
                    j2se == null ? "" : j2se.getAttribute("java-vm-args"),
                    app == null ? "" : app.getAttribute("main-class"),
                    doc.getElementsByTagName("jar").getLength(),
                    doc.getElementsByTagName("offline-allowed").getLength() > 0);
        } catch (ParserConfigurationException | SAXException | IOException e) {
            return JnlpInfo.empty();
        }
    }

    private static Element firstElement(Document doc, String tag) {
        NodeList list = doc.getElementsByTagName(tag);
        return list.getLength() == 0 ? null : (Element) list.item(0);
    }

    private static String hostOf(String codebase) {
        try {
            String host = new URI(codebase.trim()).getHost();
            return host == null ? "" : host;
        } catch (URISyntaxException e) {
            return "";
        }
    }
}
