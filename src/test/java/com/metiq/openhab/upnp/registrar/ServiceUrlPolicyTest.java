package com.metiq.openhab.upnp.registrar;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class ServiceUrlPolicyTest {

    @Test
    void acceptsSameHost() {
        assertTrue(ServiceUrlPolicy.staysOnHost(
                URI.create("http://192.0.2.11:1400/xml/ContentDirectory1.xml"), "192.0.2.11"));
    }

    @Test
    void acceptsSameHostRegardlessOfCase() {
        assertTrue(ServiceUrlPolicy.staysOnHost(
                URI.create("http://Speaker.Home:1400/xml/a.xml"), "speaker.home"));
    }

    @Test
    void rejectsDifferentHost() {
        assertFalse(ServiceUrlPolicy.staysOnHost(
                URI.create("http://evil.example:1400/xml/a.xml"), "192.0.2.11"));
    }

    @Test
    void acceptsRelativeReferenceBecauseItResolvesAgainstTheDescriptor() {
        assertTrue(ServiceUrlPolicy.staysOnHost(URI.create("/xml/a.xml"), "192.0.2.11"));
    }

    @Test
    void rejectsProtocolRelativeReference() {
        assertFalse(ServiceUrlPolicy.staysOnHost(URI.create("//evil.example/x.xml"), "192.0.2.11"));
    }

    @Test
    void ignoresAbsentUri() {
        assertTrue(ServiceUrlPolicy.staysOnHost(null, "192.0.2.11"));
    }

    @Test
    void acceptsListWhereEveryUriStaysOnHost() {
        List<URI> uris = Arrays.asList(
                URI.create("http://host/xml/a.xml"),
                null,
                URI.create("http://host:1400/control"));
        assertTrue(ServiceUrlPolicy.allStayOnHost(uris, "host"));
    }

    @Test
    void rejectsListWithOneForeignUri() {
        List<URI> uris = Arrays.asList(
                URI.create("http://host/xml/a.xml"),
                URI.create("http://other/xml/b.xml"));
        assertFalse(ServiceUrlPolicy.allStayOnHost(uris, "host"));
    }
}
