package com.metiq.openhab.upnp.registrar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.jupnp.DefaultUpnpServiceConfiguration;
import org.jupnp.UpnpService;
import org.jupnp.UpnpServiceImpl;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.types.UDN;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Integration test against the real JUPnP stack.
 *
 * <p>It proves the property that matters: a device that SSDP cannot reach, but whose descriptor is
 * reachable, ends up in JUPnP's registry in a usable state (identity, services, control URLs),
 * exactly as a natively discovered device would.
 *
 * <p>JUPnP is started on the test host's first non-loopback interface. The fixture is a plain HTTP
 * server, so no multicast is involved anywhere in this test.
 */
class JupnpIntegrationTest {

    private static final String UDN = "RINCON_INTEGRATION01";
    private static final AtomicInteger DESCRIPTORS = new AtomicInteger();
    private static final AtomicInteger SCPDS = new AtomicInteger();

    private static UpnpService upnpService;
    private static HttpServer fixture;
    private static String fixtureUrl;
    private static ScheduledExecutorService executor;

    @BeforeAll
    static void startStack() throws Exception {
        upnpService = new UpnpServiceImpl(new DefaultUpnpServiceConfiguration());
        upnpService.startup();
        executor = Executors.newSingleThreadScheduledExecutor();

        fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fixture.createContext("/device.xml", exchange -> {
            DESCRIPTORS.incrementAndGet();
            respond(exchange, descriptor(UDN));
        });
        fixture.createContext("/scpd/avt.xml", exchange -> {
            SCPDS.incrementAndGet();
            respond(exchange, scpd("AVTransport"));
        });
        fixture.createContext("/scpd/rcs.xml", exchange -> {
            SCPDS.incrementAndGet();
            respond(exchange, scpd("RenderingControl"));
        });
        fixture.start();
        fixtureUrl = "http://127.0.0.1:" + fixture.getAddress().getPort();
    }

    @AfterAll
    static void stopStack() {
        if (fixture != null) {
            fixture.stop(0);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        if (upnpService != null) {
            upnpService.shutdown();
        }
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/xml");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String descriptor(String udn) {
        return "<?xml version=\"1.0\"?>"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
                + "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>"
                + "<friendlyName>Integration Fixture</friendlyName>"
                + "<manufacturer>Fixture</manufacturer><modelName>Fixture</modelName>"
                + "<UDN>uuid:" + udn + "</UDN>"
                + "<serviceList>"
                + "<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>"
                + "<serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>"
                + "<SCPDURL>/scpd/avt.xml</SCPDURL><controlURL>/control/avt</controlURL>"
                + "<eventSubURL>/event/avt</eventSubURL></service>"
                + "<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>"
                + "<serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>"
                + "<SCPDURL>/scpd/rcs.xml</SCPDURL><controlURL>/control/rcs</controlURL>"
                + "<eventSubURL>/event/rcs</eventSubURL></service>"
                + "</serviceList></device></root>";
    }

    private static String scpd(String service) {
        String type = "AVTransport".equals(service) ? "AVTransport" : "RenderingControl";
        String action = "AVTransport".equals(service) ? "GetTransportInfo" : "GetVolume";
        return "<?xml version=\"1.0\"?>"
                + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion>"
                + "<actionList><action><name>" + action + "</name></action></actionList>"
                + "<serviceStateTable><stateVariable sendEvents=\"no\"><name>State</name>"
                + "<dataType>string</dataType></stateVariable></serviceStateTable>"
                + "</scpd>";
    }

    private StaticDeviceRegistrar registrar(String udn, String url) {
        RegistrarSettings settings = new RegistrarSettings(30, 120, 2, 60, 1_000, 2_000, 65_536);
        return new StaticDeviceRegistrar(upnpService,
                List.of(DeviceSpec.parse(udn + "|" + url)), settings, executor);
    }

    @Test
    void registersAReachableDeviceIntoTheRealRegistry() {
        RegistrarSettings settings = new RegistrarSettings(30, 120, 2, 60, 1_000, 2_000, 65_536);
        StaticDeviceRegistrar registrar = new StaticDeviceRegistrar(upnpService,
                List.of(DeviceSpec.parse(UDN + "|" + fixtureUrl + "/device.xml")), settings,
                executor);

        int descriptorsBefore = DESCRIPTORS.get();
        registrar.runOnce();

        RemoteDevice device = upnpService.getRegistry()
                .getRemoteDevice(new UDN(UDN), false);
        assertNotNull(device, "the device must be in JUPnP's registry");
        assertEquals(UDN, device.getIdentity().getUdn().getIdentifierString());
        assertEquals(2, device.getServices().length, "both services must be hydrated");
        assertTrue(DESCRIPTORS.get() > descriptorsBefore, "the descriptor must have been fetched");
        assertTrue(SCPDS.get() >= 2, "service descriptions must have been hydrated");

        int scpdsAfterFirstRun = SCPDS.get();
        registrar.runOnce();
        assertEquals(scpdsAfterFirstRun, SCPDS.get(),
                "a refresh must not re-fetch service descriptions (that would drop subscriptions)");
        assertNotNull(upnpService.getRegistry().getRemoteDevice(new UDN(UDN), false));
        registrar.close();
    }

    @Test
    void refusesADescriptorWhoseUdnDoesNotMatch() {
        StaticDeviceRegistrar registrar = registrar("RINCON_EXPECTED99", fixtureUrl + "/device.xml");
        registrar.runOnce();
        assertNull(upnpService.getRegistry().getRemoteDevice(new UDN("RINCON_EXPECTED99"), false));
        registrar.close();
    }

    @Test
    void refusesADescriptorWithAHostileServiceUrlBeforeFetchingIt() throws IOException {
        // The foreign host is a real server on 127.0.0.2 so its request count proves whether
        // anything was fetched from it.
        AtomicInteger foreignHits = new AtomicInteger();
        HttpServer foreign = HttpServer.create(new InetSocketAddress("127.0.0.2", 0), 0);
        foreign.createContext("/scpd.xml", exchange -> {
            foreignHits.incrementAndGet();
            respond(exchange, "<scpd/>");
        });
        foreign.start();
        String foreignUrl = "http://127.0.0.2:" + foreign.getAddress().getPort() + "/scpd.xml";

        HttpServer device = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String udn = "RINCON_HOSTILE01";
        device.createContext("/device.xml", exchange -> respond(exchange,
                descriptor(udn).replace("/scpd/avt.xml", foreignUrl)));
        device.start();
        try {
            String url = "http://127.0.0.1:" + device.getAddress().getPort() + "/device.xml";
            StaticDeviceRegistrar registrar = registrar(udn, url);
            registrar.runOnce();

            assertNull(upnpService.getRegistry().getRemoteDevice(new UDN(udn), false),
                    "a device whose service URL leaves the configured host must not be registered");
            assertEquals(0, foreignHits.get(),
                    "nothing may be fetched from a foreign host, not even a service description");
            registrar.close();
        } finally {
            device.stop(0);
            foreign.stop(0);
        }
    }
}