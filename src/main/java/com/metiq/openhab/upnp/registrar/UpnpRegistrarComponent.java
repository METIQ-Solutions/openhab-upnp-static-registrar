package com.metiq.openhab.upnp.registrar;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

import org.jupnp.UpnpService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * OSGi component that keeps the configured devices registered in openHAB's JUPnP service.
 *
 * <p>The reference to {@link UpnpService} is mandatory and static, so DS
 * <ul>
 *   <li>does not activate this component until JUPnP is available, and</li>
 *   <li>deactivates and reactivates it whenever the JUPnP service goes away and comes back, which
 *       is what restores the registrations after a JUPnP bundle restart.</li>
 * </ul>
 *
 * <p>Configuration is read from the PID {@value #CONFIGURATION_PID}. The component is not
 * activated at all when that configuration is absent, so an unconfigured installation has no
 * effect on the UPnP stack.
 */
@Component(service = {}, immediate = true, configurationPid = UpnpRegistrarComponent.CONFIGURATION_PID, configurationPolicy = org.osgi.service.component.annotations.ConfigurationPolicy.REQUIRE)
public class UpnpRegistrarComponent {

    public static final String CONFIGURATION_PID = "com.metiq.openhab.upnp.registrar";

    private static final Logger LOGGER = LoggerFactory.getLogger(UpnpRegistrarComponent.class);

    private final AtomicInteger threadCounter = new AtomicInteger();

    private volatile UpnpService upnpService;
    private volatile StaticDeviceRegistrar registrar;
    private volatile ScheduledExecutorService executor;

    @Reference(cardinality = ReferenceCardinality.MANDATORY, policy = ReferencePolicy.STATIC)
    protected void setUpnpService(UpnpService service) {
        this.upnpService = service;
    }

    protected void unsetUpnpService(UpnpService service) {
        this.upnpService = null;
    }

    @Activate
    protected void activate(Map<String, Object> properties) {
        List<DeviceSpec> specs;
        RegistrarSettings settings;
        try {
            specs = parseDevices(properties);
            settings = RegistrarSettings.from(properties);
        } catch (IllegalArgumentException e) {
            // Fail closed: a configuration error must never half-register a device set.
            LOGGER.error("Static UPnP registrar is disabled because its configuration is invalid: {}",
                    e.getMessage());
            return;
        }
        if (specs.isEmpty()) {
            LOGGER.info("Static UPnP registrar has no configured devices; nothing to do.");
            return;
        }

        UpnpService service = upnpService;
        if (service == null) {
            LOGGER.error("Static UPnP registrar activated without a JUPnP service; nothing registered.");
            return;
        }

        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable,
                    "upnp-static-registrar-" + threadCounter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        ScheduledExecutorService newExecutor = Executors.newSingleThreadScheduledExecutor(factory);
        StaticDeviceRegistrar newRegistrar =
                new StaticDeviceRegistrar(service, specs, settings, newExecutor);
        this.executor = newExecutor;
        this.registrar = newRegistrar;
        newRegistrar.start();

        LOGGER.info("Static UPnP registrar started with {} device(s), refresh {}s, TTL {}s.",
                specs.size(), settings.refreshIntervalSeconds(), settings.registryTtlSeconds());
    }

    @Deactivate
    protected void deactivate() {
        StaticDeviceRegistrar current = registrar;
        registrar = null;
        if (current != null) {
            current.close();
        }
        ScheduledExecutorService currentExecutor = executor;
        executor = null;
        if (currentExecutor != null) {
            currentExecutor.shutdownNow();
        }
        LOGGER.info("Static UPnP registrar stopped.");
    }

    private static List<DeviceSpec> parseDevices(Map<String, Object> properties) {
        Object raw = properties == null ? null : properties.get("devices");
        List<DeviceSpec> specs = new ArrayList<>();
        if (raw == null) {
            return specs;
        }
        if (raw instanceof String[] entries) {
            for (String entry : entries) {
                specs.add(DeviceSpec.parse(entry));
            }
        } else if (raw instanceof Iterable<?> entries) {
            for (Object entry : entries) {
                specs.add(DeviceSpec.parse(String.valueOf(entry)));
            }
        } else {
            // A single entry, or a String[] rendered as one comma-separated value by a hand-written
            // .cfg file.
            for (String entry : raw.toString().split(",")) {
                if (!entry.isBlank()) {
                    specs.add(DeviceSpec.parse(entry));
                }
            }
        }

        List<String> seen = new ArrayList<>();
        for (DeviceSpec spec : specs) {
            if (seen.contains(spec.udn())) {
                throw new IllegalArgumentException("UDN configured more than once: " + spec.udn());
            }
            seen.add(spec.udn());
        }
        return specs;
    }
}
