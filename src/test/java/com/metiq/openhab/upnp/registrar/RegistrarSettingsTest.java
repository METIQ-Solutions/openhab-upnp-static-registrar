package com.metiq.openhab.upnp.registrar;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;

import org.junit.jupiter.api.Test;

class RegistrarSettingsTest {

    @Test
    void defaultsAreValid() {
        RegistrarSettings.defaults();
    }

    @Test
    void rejectsRefreshThatWouldExpireBeforeRefresh() {
        assertThrows(IllegalArgumentException.class,
                () -> new RegistrarSettings(1_000, 1_800, 2, 900, 5_000, 10_000, 1_048_576));
    }

    @Test
    void rejectsBackoffShorterThanRefresh() {
        assertThrows(IllegalArgumentException.class,
                () -> new RegistrarSettings(300, 1_800, 2, 60, 5_000, 10_000, 1_048_576));
    }

    @Test
    void rejectsOutOfRangeTimeout() {
        assertThrows(IllegalArgumentException.class,
                () -> new RegistrarSettings(300, 1_800, 2, 900, 10, 10_000, 1_048_576));
    }

    @Test
    void readsStringValues() {
        RegistrarSettings settings = RegistrarSettings.from(Map.of(
                "refreshIntervalSeconds", "60",
                "registryTtlSeconds", "600"));
        org.junit.jupiter.api.Assertions.assertEquals(60, settings.refreshIntervalSeconds());
        org.junit.jupiter.api.Assertions.assertEquals(600, settings.registryTtlSeconds());
    }

    @Test
    void readsIntegerValues() {
        RegistrarSettings settings = RegistrarSettings.from(Map.of(
                "refreshIntervalSeconds", 120,
                "failureThreshold", 3));
        org.junit.jupiter.api.Assertions.assertEquals(120, settings.refreshIntervalSeconds());
        org.junit.jupiter.api.Assertions.assertEquals(3, settings.failureThreshold());
    }

    @Test
    void rejectsNonNumericValue() {
        assertThrows(IllegalArgumentException.class,
                () -> RegistrarSettings.from(Map.of("refreshIntervalSeconds", "soon")));
    }
}
