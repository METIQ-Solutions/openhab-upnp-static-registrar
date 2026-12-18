package com.metiq.openhab.upnp.registrar;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One operator-configured device: the UDN it must present and where to fetch its descriptor.
 *
 * <p>The wire format in the OSGi configuration is {@code <udn>|<descriptor-url>}, one entry per
 * device. The UDN may be written with or without the {@code uuid:} prefix; it is normalised to the
 * bare identifier because that is what JUPnP's {@link org.jupnp.model.types.UDN} uses internally.
 */
public final class DeviceSpec {

    private static final Pattern UDN_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]*");
    private static final String UUID_PREFIX = "uuid:";

    private final String udn;
    private final URI descriptorUri;

    private DeviceSpec(String udn, URI descriptorUri) {
        this.udn = udn;
        this.descriptorUri = descriptorUri;
    }

    /**
     * Parses one configuration entry.
     *
     * @throws IllegalArgumentException if the entry is malformed; the caller is expected to fail
     *         closed rather than skip the entry silently
     */
    public static DeviceSpec parse(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("device entry is null");
        }
        String entry = raw.trim();
        if (entry.isEmpty()) {
            throw new IllegalArgumentException("device entry is empty");
        }
        int separator = entry.indexOf('|');
        if (separator < 0) {
            throw new IllegalArgumentException(
                    "device entry must be '<udn>|<descriptor-url>', got: " + entry);
        }
        String udn = normalizeUdn(entry.substring(0, separator));
        URI uri = parseDescriptorUri(entry.substring(separator + 1).trim());
        return new DeviceSpec(udn, uri);
    }

    /** Strips an optional {@code uuid:} prefix and rejects anything that is not a plain identifier. */
    public static String normalizeUdn(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("UDN is null");
        }
        String udn = raw.trim();
        if (udn.toLowerCase(Locale.ROOT).startsWith(UUID_PREFIX)) {
            udn = udn.substring(UUID_PREFIX.length()).trim();
        }
        if (udn.isEmpty()) {
            throw new IllegalArgumentException("UDN is empty");
        }
        if (!UDN_PATTERN.matcher(udn).matches()) {
            throw new IllegalArgumentException("UDN contains unsupported characters: " + raw);
        }
        return udn;
    }

    private static URI parseDescriptorUri(String raw) {
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("descriptor URL is empty");
        }
        final URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("descriptor URL is not a valid URI: " + raw, e);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("descriptor URL must use http or https: " + raw);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("descriptor URL has no host: " + raw);
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("descriptor URL must not carry user info: " + raw);
        }
        if (uri.getPort() > 65535) {
            throw new IllegalArgumentException("descriptor URL has an invalid port: " + raw);
        }
        if (uri.getFragment() != null) {
            throw new IllegalArgumentException("descriptor URL must not carry a fragment: " + raw);
        }
        return uri;
    }

    /** Bare UDN identifier, without the {@code uuid:} prefix. */
    public String udn() {
        return udn;
    }

    /** Absolute descriptor URL as configured. */
    public URI descriptorUri() {
        return descriptorUri;
    }

    /** Host the device must be reachable on; every resolved service URL is checked against it. */
    public String expectedHost() {
        return descriptorUri.getHost();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DeviceSpec other)) {
            return false;
        }
        return udn.equals(other.udn) && descriptorUri.equals(other.descriptorUri);
    }

    @Override
    public int hashCode() {
        return Objects.hash(udn, descriptorUri);
    }

    @Override
    public String toString() {
        return udn + "|" + descriptorUri;
    }
}
