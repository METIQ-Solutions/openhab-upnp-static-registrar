package com.metiq.openhab.upnp.registrar;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Fetches and pre-validates a UPnP device descriptor.
 *
 * <p>The descriptor is parsed <em>before</em> it is handed to JUPnP, so a device whose advertised
 * service URLs leave the configured host is rejected while nothing has been fetched from those
 * URLs yet. JUPnP only ever sees descriptors that passed this check.
 *
 * <p>Security posture: the request goes to exactly the configured URL, redirects are refused, the
 * response is bounded in time and size, and the XML parser has DTDs, external entities and
 * XInclude disabled.
 */
public final class DescriptorFetcher {

    /** A descriptor that passed parsing: the UDN it declares and every absolute service URL. */
    public record Descriptor(String udn, List<URI> advertisedUris) {
    }

    private final int connectTimeoutMillis;
    private final int readTimeoutMillis;
    private final int maxBytes;

    public DescriptorFetcher(int connectTimeoutMillis, int readTimeoutMillis, int maxBytes) {
        this.connectTimeoutMillis = connectTimeoutMillis;
        this.readTimeoutMillis = readTimeoutMillis;
        this.maxBytes = maxBytes;
    }

    /**
     * Fetches and parses the descriptor.
     *
     * @throws IOException when the device is unreachable, answers with a non-200 status, redirects,
     *         exceeds the size limit, or the body is not a descriptor with a UDN
     */
    public Descriptor fetch(URI descriptorUri) throws IOException {
        URL url = descriptorUri.toURL();
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(connectTimeoutMillis);
            connection.setReadTimeout(readTimeoutMillis);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "text/xml, application/xml");
            connection.setRequestProperty("Connection", "close");

            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("descriptor request returned HTTP " + status
                        + (status >= 300 && status < 400 ? " (redirects are refused)" : ""));
            }
            return parse(readBounded(connection.getInputStream()), descriptorUri);
        } finally {
            connection.disconnect();
        }
    }

    private byte[] readBounded(InputStream in) throws IOException {
        try (in) {
            byte[] buffer = new byte[8192];
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("descriptor exceeds " + maxBytes + " bytes");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private Descriptor parse(byte[] body, URI descriptorUri) throws IOException {
        Document document;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            document = builder.parse(new ByteArrayInputStream(body));
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("descriptor is not well-formed XML: " + e.getMessage(), e);
        }

        NodeList udns = document.getElementsByTagNameNS("*", "UDN");
        if (udns.getLength() == 0) {
            throw new IOException("descriptor declares no UDN");
        }
        String udn = normalizeUdn(udns.item(0).getTextContent());
        if (udn.isEmpty()) {
            throw new IOException("descriptor declares an empty UDN");
        }

        URI base = descriptorUri;
        NodeList urlBases = document.getElementsByTagNameNS("*", "URLBase");
        if (urlBases.getLength() > 0) {
            String urlBase = urlBases.item(0).getTextContent();
            if (urlBase != null && !urlBase.isBlank()) {
                URI declared = resolve(descriptorUri, urlBase.trim());
                if (declared == null) {
                    throw new IOException("descriptor declares an unusable URLBase: " + urlBase);
                }
                base = declared;
            }
        }

        List<URI> advertised = new ArrayList<>();
        // Every service element, including those of embedded devices: getElementsByTagNameNS walks
        // the whole document, so a nested device cannot hide a foreign URL from this check.
        NodeList services = document.getElementsByTagNameNS("*", "service");
        for (int i = 0; i < services.getLength(); i++) {
            Node node = services.item(i);
            if (!(node instanceof Element service)) {
                continue;
            }
            addResolved(advertised, base, firstChildText(service, "SCPDURL"));
            addResolved(advertised, base, firstChildText(service, "controlURL"));
            addResolved(advertised, base, firstChildText(service, "eventSubURL"));
        }
        return new Descriptor(udn, List.copyOf(advertised));
    }

    private static void addResolved(List<URI> target, URI base, String raw) throws IOException {
        if (raw == null || raw.isBlank()) {
            return;
        }
        URI resolved = resolve(base, raw.trim());
        if (resolved == null) {
            throw new IOException("descriptor declares an unusable service URL: " + raw);
        }
        target.add(resolved);
    }

    /** Resolves a possibly relative reference; returns null when the result has no usable host. */
    static URI resolve(URI base, String reference) {
        try {
            URI resolved = base.resolve(new URI(reference));
            if (resolved.getHost() == null || resolved.getScheme() == null) {
                return null;
            }
            String scheme = resolved.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return null;
            }
            return resolved;
        } catch (URISyntaxException | IllegalArgumentException e) {
            return null;
        }
    }

    private static String firstChildText(Element parent, String name) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE && name.equals(child.getLocalName())) {
                return child.getTextContent();
            }
        }
        return null;
    }

    static String normalizeUdn(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        if (value.toLowerCase(Locale.ROOT).startsWith("uuid:")) {
            value = value.substring("uuid:".length()).trim();
        }
        return value;
    }
}