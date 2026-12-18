package com.metiq.openhab.upnp.registrar;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.jupnp.UpnpService;
import org.jupnp.model.ValidationException;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.types.UDN;
import org.jupnp.protocol.RetrieveRemoteDescriptors;
import org.jupnp.registry.Registry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps a set of operator-configured devices present in openHAB's JUPnP registry.
 *
 * <p>This is the only mechanism at work: JUPnP's registry is what
 * {@code UpnpIOService.isRegistered()} consults, so a device placed there behaves exactly like a
 * device that arrived over SSDP. Nothing here talks to a binding.
 *
 * <p>Lifecycle per device:
 * <ol>
 *   <li>fetch the descriptor from the configured URL and check the UDN it declares;</li>
 *   <li>if the UDN does not match, register nothing and back off (fail closed);</li>
 *   <li>if the UDN is absent from the registry, let JUPnP retrieve and hydrate the descriptor;</li>
 *   <li>otherwise refresh only the registry entry's expiry, which leaves services, control URLs
 *       and event subscriptions untouched;</li>
 *   <li>while a device keeps failing, stop refreshing it so its entry expires naturally.</li>
 * </ol>
 *
 * <p>The class is deliberately free of OSGi types so it can be tested with an injected executor.
 */
public final class StaticDeviceRegistrar implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(StaticDeviceRegistrar.class);

    /** How often the per-device deadlines are evaluated. */
    private static final long TICK_SECONDS = 5;

    private final UpnpService upnpService;
    private final List<DeviceState> devices = new ArrayList<>();
    private final RegistrarSettings settings;
    private final DescriptorFetcher fetcher;
    private final ScheduledExecutorService scheduler;

    private ScheduledFuture<?> ticker;
    private volatile boolean closed;

    public StaticDeviceRegistrar(UpnpService upnpService, List<DeviceSpec> specs,
            RegistrarSettings settings, ScheduledExecutorService scheduler) {
        this.upnpService = upnpService;
        this.settings = settings;
        this.scheduler = scheduler;
        this.fetcher = new DescriptorFetcher(settings.connectTimeoutMillis(),
                settings.readTimeoutMillis(), settings.maxDescriptorBytes());
        for (DeviceSpec spec : specs) {
            devices.add(new DeviceState(spec));
        }
    }

    /** Starts periodic reconciliation. The first pass runs immediately. */
    public void start() {
        if (closed) {
            throw new IllegalStateException("registrar is closed");
        }
        if (ticker != null) {
            return;
        }
        ticker = scheduler.scheduleWithFixedDelay(this::runSafely, 0, TICK_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * One reconciliation pass. Visible for tests, which drive it directly instead of waiting for
     * the ticker.
     */
    public void runOnce() {
        if (closed) {
            return;
        }
        long now = System.currentTimeMillis();
        for (DeviceState state : devices) {
            if (now < state.nextAttemptAt) {
                continue;
            }
            try {
                reconcile(state, now);
            } catch (RuntimeException e) {
                onFailure(state, now, "unexpected failure: " + e);
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        ScheduledFuture<?> future = ticker;
        ticker = null;
        if (future != null) {
            future.cancel(false);
        }
        // Deliberately does not remove anything from the registry: entries created here expire on
        // their own, and a natively discovered device must never be touched by our shutdown.
    }

    private void runSafely() {
        try {
            runOnce();
        } catch (RuntimeException e) {
            // A tick must never kill the scheduled task.
            LOGGER.warn("Static UPnP registrar tick failed: {}", e.toString());
        }
    }

    private void reconcile(DeviceState state, long now) {
        DescriptorFetcher.Descriptor descriptor;
        try {
            descriptor = fetcher.fetch(state.spec.descriptorUri());
        } catch (IOException e) {
            onFailure(state, now, "descriptor fetch failed: " + e.getMessage());
            return;
        }

        if (!descriptor.udn().equals(state.spec.udn())) {
            // The address no longer belongs to the configured device. Register nothing; leave any
            // natively discovered device of that UDN alone.
            state.consecutiveFailures++;
            state.registered = false;
            state.nextAttemptAt = now + TimeUnit.SECONDS.toMillis(settings.maxBackoffSeconds());
            LOGGER.error(
                    "Refusing to register {}: the descriptor at {} declares UDN '{}'. Nothing was registered.",
                    state.spec.udn(), state.spec.descriptorUri(), descriptor.udn());
            return;
        }

        // Reject a foreign service URL here, before JUPnP retrieves any service description: the
        // descriptor has been parsed but nothing advertised in it has been contacted yet.
        if (!ServiceUrlPolicy.allStayOnHost(descriptor.advertisedUris(), state.spec.expectedHost())) {
            state.consecutiveFailures++;
            state.registered = false;
            state.nextAttemptAt = now + TimeUnit.SECONDS.toMillis(settings.maxBackoffSeconds());
            LOGGER.error(
                    "Refusing to register {}: its descriptor advertises a URL outside {}. Nothing was registered and no service description was requested.",
                    state.spec.udn(), state.spec.expectedHost());
            return;
        }

        UDN udn = new UDN(state.spec.udn());
        RemoteDeviceIdentity identity = identity(state);
        Registry registry = upnpService.getRegistry();

        RemoteDevice existing = registry.getRemoteDevice(udn, false);
        if (existing == null) {
            if (!register(state, identity, registry, udn)) {
                return;
            }
        } else {
            // Refresh the expiry only. This does not re-fetch the descriptor, so services and
            // GENA subscriptions are preserved.
            if (!registry.update(identity)) {
                // The entry vanished between the lookup and the update; register it again.
                if (!register(state, identity, registry, udn)) {
                    return;
                }
            }
        }

        if (state.consecutiveFailures > 0 || !state.registered) {
            LOGGER.info("Static UPnP device {} is available at {}", state.spec.udn(),
                    state.spec.descriptorUri());
        }
        state.consecutiveFailures = 0;
        state.registered = true;
        state.nextAttemptAt = now + TimeUnit.SECONDS.toMillis(settings.refreshIntervalSeconds());
    }

    private boolean register(DeviceState state, RemoteDeviceIdentity identity, Registry registry, UDN udn) {
        LOGGER.info("Registering static UPnP device {} from {}", state.spec.udn(),
                state.spec.descriptorUri());
        try {
            new RetrieveRemoteDescriptors(upnpService, new RemoteDevice(identity)).run();
        } catch (ValidationException e) {
            onFailure(state, System.currentTimeMillis(), "device identity rejected: " + e.getMessage());
            return false;
        } catch (RuntimeException e) {
            onFailure(state, System.currentTimeMillis(), "descriptor retrieval failed: " + e);
            return false;
        }

        RemoteDevice registered = registry.getRemoteDevice(udn, false);
        if (registered == null) {
            onFailure(state, System.currentTimeMillis(), "JUPnP did not register the device");
            return false;
        }
        if (!servicesStayOnHost(registered, state.spec.expectedHost())) {
            // A descriptor that points its SCPD, control or event URLs at a different host would
            // make openHAB talk to an unrelated endpoint. Undo the registration we just made.
            registry.removeDevice(registered);
            state.consecutiveFailures++;
            state.registered = false;
            state.nextAttemptAt = System.currentTimeMillis()
                    + TimeUnit.SECONDS.toMillis(settings.maxBackoffSeconds());
            LOGGER.error(
                    "Refusing {}: a service URL points outside {}. The registration was removed.",
                    state.spec.udn(), state.spec.expectedHost());
            return false;
        }
        return true;
    }

    private void onFailure(DeviceState state, long now, String reason) {
        state.consecutiveFailures++;
        state.registered = false;
        long exponent = Math.min(state.consecutiveFailures, 10);
        long backoffSeconds = Math.min(settings.maxBackoffSeconds(),
                settings.refreshIntervalSeconds() * (1L << exponent));
        state.nextAttemptAt = now + TimeUnit.SECONDS.toMillis(backoffSeconds);

        if (state.consecutiveFailures == 1) {
            LOGGER.warn("Static UPnP device {} is unavailable: {}. Retrying in {}s.",
                    state.spec.udn(), reason, backoffSeconds);
        } else {
            LOGGER.debug("Static UPnP device {} still unavailable: {}. Retrying in {}s.",
                    state.spec.udn(), reason, backoffSeconds);
        }
    }

    private RemoteDeviceIdentity identity(DeviceState state) {
        URL descriptorUrl;
        try {
            descriptorUrl = state.spec.descriptorUri().toURL();
        } catch (IOException e) {
            throw new IllegalStateException("descriptor URL cannot be converted: "
                    + state.spec.descriptorUri(), e);
        }
        return new RemoteDeviceIdentity(new UDN(state.spec.udn()), settings.registryTtlSeconds(),
                descriptorUrl, null, null);
    }

    private static boolean servicesStayOnHost(RemoteDevice device, String expectedHost) {
        List<URI> uris = new ArrayList<>();
        for (RemoteService service : device.getServices()) {
            uris.add(service.getDescriptorURI());
            uris.add(service.getControlURI());
            uris.add(service.getEventSubscriptionURI());
        }
        if (!ServiceUrlPolicy.allStayOnHost(uris, expectedHost)) {
            LOGGER.error("A service URL of {} points outside {}", device.getIdentity().getUdn(),
                    expectedHost);
            return false;
        }
        return true;
    }

    /** Test seam: number of devices currently considered registered. */
    int registeredCount() {
        int count = 0;
        for (DeviceState state : devices) {
            if (state.registered) {
                count++;
            }
        }
        return count;
    }

    private static final class DeviceState {
        private final DeviceSpec spec;
        private int consecutiveFailures;
        private boolean registered;
        private long nextAttemptAt;

        private DeviceState(DeviceSpec spec) {
            this.spec = spec;
        }
    }
}
