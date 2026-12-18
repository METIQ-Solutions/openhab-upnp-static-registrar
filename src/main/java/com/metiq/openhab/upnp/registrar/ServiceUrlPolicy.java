package com.metiq.openhab.upnp.registrar;

import java.net.URI;
import java.util.List;

/**
 * Decide whether every URL a device advertises stays on the host it was configured with.
 *
 * <p>A UPnP device descriptor may carry absolute URLs for its service description (SCPD), control
 * endpoint and event subscription endpoint. A compromised or misconfigured device could point
 * those at an unrelated host, which would make openHAB send requests there. Registration is only
 * accepted while every advertised URL stays on the configured host.
 */
public final class ServiceUrlPolicy {

    private ServiceUrlPolicy() {
    }

    /** True when the URI is absent, relative, or carries a host equal to {@code expectedHost}. */
    public static boolean staysOnHost(URI uri, String expectedHost) {
        if (uri == null) {
            return true;
        }
        String host = uri.getHost();
        if (host == null) {
            // A relative reference (no authority) is resolved by JUPnP against the device's own
            // descriptor URL, so it cannot leave the configured host. A protocol-relative
            // reference ("//other/x") does carry an authority and is rejected below.
            return !uri.toString().startsWith("//");
        }
        return expectedHost != null && host.equalsIgnoreCase(expectedHost);
    }

    /** True when every non-null URI stays on {@code expectedHost}. */
    public static boolean allStayOnHost(List<URI> uris, String expectedHost) {
        for (URI uri : uris) {
            if (!staysOnHost(uri, expectedHost)) {
                return false;
            }
        }
        return true;
    }
}
