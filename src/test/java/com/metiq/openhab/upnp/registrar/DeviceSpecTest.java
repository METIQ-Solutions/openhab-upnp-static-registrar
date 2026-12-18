package com.metiq.openhab.upnp.registrar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class DeviceSpecTest {

    @Test
    void parsesUdnAndUrl() {
        DeviceSpec spec = DeviceSpec.parse(
                "RINCON_00000000000001400|http://192.0.2.11:1400/xml/device_description.xml");
        assertEquals("RINCON_00000000000001400", spec.udn());
        assertEquals("192.0.2.11", spec.expectedHost());
        assertEquals(1400, spec.descriptorUri().getPort());
    }

    @Test
    void stripsUuidPrefix() {
        DeviceSpec spec = DeviceSpec.parse(
                " uuid:RINCON_00000000000002400 | http://speaker.local:1400/xml/device_description.xml ");
        assertEquals("RINCON_00000000000002400", spec.udn());
    }

    @Test
    void toleratesSurroundingWhitespace() {
        assertEquals("RINCON_X", DeviceSpec.normalizeUdn("  uuid:RINCON_X  "));
    }

    @Test
    void rejectsEntryWithoutSeparator() {
        assertThrows(IllegalArgumentException.class,
                () -> DeviceSpec.parse("RINCON_1"));
    }

    @Test
    void rejectsEmptyEntry() {
        assertThrows(IllegalArgumentException.class, () -> DeviceSpec.parse("   "));
    }

    @Test
    void rejectsNonHttpScheme() {
        assertThrows(IllegalArgumentException.class,
                () -> DeviceSpec.parse("RINCON_1|ftp://host/description.xml"));
    }

    @Test
    void rejectsUrlWithoutHost() {
        assertThrows(IllegalArgumentException.class,
                () -> DeviceSpec.parse("RINCON_1|http:///description.xml"));
    }

    @Test
    void rejectsUserInfo() {
        assertThrows(IllegalArgumentException.class,
                () -> DeviceSpec.parse("RINCON_1|http://user:pass@host/description.xml"));
    }

    @Test
    void rejectsUdnWithIllegalCharacters() {
        assertThrows(IllegalArgumentException.class,
                () -> DeviceSpec.parse("RINCON 1|http://host/description.xml"));
    }

    @Test
    void rejectsEmptyUdn() {
        assertThrows(IllegalArgumentException.class,
                () -> DeviceSpec.parse("|http://host/description.xml"));
    }
}
