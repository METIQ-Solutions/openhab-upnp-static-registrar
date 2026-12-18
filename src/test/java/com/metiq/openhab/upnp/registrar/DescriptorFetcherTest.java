package com.metiq.openhab.upnp.registrar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DescriptorFetcherTest {

    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private void serve(String path, int status, String body) {
        server.createContext(path, exchange -> respond(exchange, status, body));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/xml");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String descriptor(String udn) {
        return "<?xml version=\"1.0\"?>"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
                + "<deviceType>urn:schemas-upnp-org:device:ZonePlayer:1</deviceType>"
                + "<friendlyName>Fixture</friendlyName>"
                + "<UDN>uuid:" + udn + "</UDN>"
                + "<serviceList><service>"
                + "<serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>"
                + "<serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>"
                + "<SCPDURL>/scpd/avt.xml</SCPDURL>"
                + "<controlURL>/control/avt</controlURL>"
                + "<eventSubURL>/event/avt</eventSubURL>"
                + "</service></serviceList>"
                + "</device></root>";
    }

    private DescriptorFetcher fetcher() {
        return new DescriptorFetcher(1_000, 1_000, 65_536);
    }

    @Test
    void returnsDeclaredUdnWithoutPrefix() throws Exception {
        serve("/ok.xml", 200, descriptor("RINCON_TEST1"));
        assertEquals("RINCON_TEST1",
                fetcher().fetch(URI.create(baseUrl + "/ok.xml")).udn());
    }

    @Test
    void resolvesRelativeServiceUrlsAgainstTheDescriptor() throws Exception {
        serve("/ok.xml", 200, descriptor("RINCON_TEST1"));
        var descriptor = fetcher().fetch(URI.create(baseUrl + "/ok.xml"));
        assertEquals(3, descriptor.advertisedUris().size());
        assertTrue(descriptor.advertisedUris().stream()
                .allMatch(uri -> "127.0.0.1".equals(uri.getHost())), descriptor.advertisedUris().toString());
        assertTrue(descriptor.advertisedUris().contains(URI.create(baseUrl + "/control/avt")));
    }

    @Test
    void resolvesServiceUrlsAgainstAnAbsoluteUrlBase() throws Exception {
        String body = "<?xml version=\"1.0\"?>"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
                + "<URLBase>http://10.9.9.9:1400/</URLBase>"
                + "<UDN>uuid:RINCON_TEST2</UDN>"
                + "<serviceList><service><SCPDURL>/scpd/a.xml</SCPDURL>"
                + "<controlURL>/c</controlURL><eventSubURL>/e</eventSubURL></service></serviceList>"
                + "</device></root>";
        serve("/base.xml", 200, body);
        var descriptor = fetcher().fetch(URI.create(baseUrl + "/base.xml"));
        assertTrue(descriptor.advertisedUris().stream()
                .allMatch(uri -> "10.9.9.9".equals(uri.getHost())), descriptor.advertisedUris().toString());
    }

    @Test
    void collectsServiceUrlsOfEmbeddedDevices() throws Exception {
        String body = "<?xml version=\"1.0\"?>"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
                + "<UDN>uuid:RINCON_TEST3</UDN>"
                + "<serviceList><service><SCPDURL>/a.xml</SCPDURL>"
                + "<controlURL>/c</controlURL><eventSubURL>/e</eventSubURL></service></serviceList>"
                + "<deviceList><device><UDN>uuid:EMBEDDED1</UDN>"
                + "<serviceList><service><SCPDURL>http://198.51.100.7/x.xml</SCPDURL>"
                + "<controlURL>/c2</controlURL><eventSubURL>/e2</eventSubURL></service></serviceList>"
                + "</device></deviceList></device></root>";
        serve("/embedded.xml", 200, body);
        var descriptor = fetcher().fetch(URI.create(baseUrl + "/embedded.xml"));
        assertTrue(descriptor.advertisedUris().stream()
                .anyMatch(uri -> "198.51.100.7".equals(uri.getHost())),
                "an embedded device's foreign URL must be visible to the pre-check");
    }

    @Test
    void rejectsMalformedXml() {
        serve("/bad.xml", 200, "<root><device>");
        assertThrows(IOException.class, () -> fetcher().fetch(URI.create(baseUrl + "/bad.xml")));
    }

    @Test
    void rejectsDescriptorWithoutUdn() {
        serve("/noudn.xml", 200,
                "<?xml version=\"1.0\"?><root><device><friendlyName>x</friendlyName></device></root>");
        assertThrows(IOException.class, () -> fetcher().fetch(URI.create(baseUrl + "/noudn.xml")));
    }

    @Test
    void rejectsDoctypeToPreventEntityExpansion() {
        serve("/xxe.xml", 200,
                "<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                        + "<root><device><UDN>&e;</UDN></device></root>");
        assertThrows(IOException.class, () -> fetcher().fetch(URI.create(baseUrl + "/xxe.xml")));
    }

    @Test
    void refusesRedirects() {
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", baseUrl + "/ok.xml");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        serve("/ok.xml", 200, descriptor("RINCON_TEST1"));
        IOException error = assertThrows(IOException.class,
                () -> fetcher().fetch(URI.create(baseUrl + "/redirect")));
        assertTrue(error.getMessage().contains("redirect"), error.getMessage());
    }

    @Test
    void rejectsErrorStatus() {
        serve("/missing.xml", 404, "not found");
        assertThrows(IOException.class, () -> fetcher().fetch(URI.create(baseUrl + "/missing.xml")));
    }

    @Test
    void rejectsOversizedDescriptor() {
        serve("/big.xml", 200, descriptor("RINCON_TEST1") + " ".repeat(4_096));
        DescriptorFetcher small = new DescriptorFetcher(1_000, 1_000, 1_024);
        assertThrows(IOException.class, () -> small.fetch(URI.create(baseUrl + "/big.xml")));
    }

    @Test
    void timesOutOnSlowDevice() {
        server.createContext("/slow.xml", exchange -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, descriptor("RINCON_TEST1"));
        });
        DescriptorFetcher impatient = new DescriptorFetcher(500, 300, 65_536);
        assertThrows(IOException.class, () -> impatient.fetch(URI.create(baseUrl + "/slow.xml")));
    }
}