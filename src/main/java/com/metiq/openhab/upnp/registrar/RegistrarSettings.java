package com.metiq.openhab.upnp.registrar;

import java.util.Map;

/**
 * Tuning contract for the registrar.
 *
 * <p>The defaults are deliberately conservative: a five-minute refresh against a thirty-minute
 * registry lifetime means a healthy device is refreshed six times per lifetime, and an unreachable
 * device stops being refreshed after {@code failureThreshold} consecutive failures, so its registry
 * entry expires on its own.
 */
public record RegistrarSettings(
        int refreshIntervalSeconds,
        int registryTtlSeconds,
        int failureThreshold,
        int maxBackoffSeconds,
        int connectTimeoutMillis,
        int readTimeoutMillis,
        int maxDescriptorBytes) {

    public static final int DEFAULT_REFRESH_SECONDS = 300;
    public static final int DEFAULT_TTL_SECONDS = 1800;
    public static final int DEFAULT_FAILURE_THRESHOLD = 2;
    public static final int DEFAULT_MAX_BACKOFF_SECONDS = 900;
    public static final int DEFAULT_CONNECT_TIMEOUT_MILLIS = 5000;
    public static final int DEFAULT_READ_TIMEOUT_MILLIS = 10000;
    public static final int DEFAULT_MAX_DESCRIPTOR_BYTES = 1_048_576;

    public RegistrarSettings {
        require(refreshIntervalSeconds, 5, 86_400, "refreshIntervalSeconds");
        require(registryTtlSeconds, 60, 86_400, "registryTtlSeconds");
        require(failureThreshold, 1, 10, "failureThreshold");
        require(maxBackoffSeconds, 10, 86_400, "maxBackoffSeconds");
        require(connectTimeoutMillis, 500, 60_000, "connectTimeoutMillis");
        require(readTimeoutMillis, 500, 60_000, "readTimeoutMillis");
        require(maxDescriptorBytes, 1_024, 8_388_608, "maxDescriptorBytes");
        if (refreshIntervalSeconds * 2L > registryTtlSeconds) {
            throw new IllegalArgumentException(
                    "refreshIntervalSeconds (" + refreshIntervalSeconds
                            + ") must be at most half of registryTtlSeconds (" + registryTtlSeconds
                            + ") so a healthy device is refreshed before it expires");
        }
        if (maxBackoffSeconds < refreshIntervalSeconds) {
            throw new IllegalArgumentException(
                    "maxBackoffSeconds (" + maxBackoffSeconds
                            + ") must not be shorter than refreshIntervalSeconds ("
                            + refreshIntervalSeconds + ")");
        }
    }

    public static RegistrarSettings defaults() {
        return new RegistrarSettings(
                DEFAULT_REFRESH_SECONDS,
                DEFAULT_TTL_SECONDS,
                DEFAULT_FAILURE_THRESHOLD,
                DEFAULT_MAX_BACKOFF_SECONDS,
                DEFAULT_CONNECT_TIMEOUT_MILLIS,
                DEFAULT_READ_TIMEOUT_MILLIS,
                DEFAULT_MAX_DESCRIPTOR_BYTES);
    }

    /** Reads the settings from an OSGi configuration map, falling back to the defaults. */
    public static RegistrarSettings from(Map<String, Object> properties) {
        return new RegistrarSettings(
                intValue(properties, "refreshIntervalSeconds", DEFAULT_REFRESH_SECONDS),
                intValue(properties, "registryTtlSeconds", DEFAULT_TTL_SECONDS),
                intValue(properties, "failureThreshold", DEFAULT_FAILURE_THRESHOLD),
                intValue(properties, "maxBackoffSeconds", DEFAULT_MAX_BACKOFF_SECONDS),
                intValue(properties, "connectTimeoutMillis", DEFAULT_CONNECT_TIMEOUT_MILLIS),
                intValue(properties, "readTimeoutMillis", DEFAULT_READ_TIMEOUT_MILLIS),
                intValue(properties, "maxDescriptorBytes", DEFAULT_MAX_DESCRIPTOR_BYTES));
    }

    /**
     * Reads an integer setting. Configuration Admin may hand over a String, an Integer or a Long
     * depending on how the value was written, so all three are accepted.
     */
    static int intValue(Map<String, Object> properties, String key, int fallback) {
        Object value = properties == null ? null : properties.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = value.toString().trim();
        if (text.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("setting '" + key + "' is not an integer: " + text, e);
        }
    }

    private static void require(int value, int min, int max, String name) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    name + " must be between " + min + " and " + max + ", got " + value);
        }
    }
}
