package com.metiq.openhab.upnp.registrar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.jupnp.UpnpService;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.registry.Registry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class StaticDeviceRegistrarTest {

    private static final String UDN = "TEST-DEVICE-0001";

    private HttpServer server;
    private String baseUrl;
    private UpnpService upnpService;
    private Registry registry;
    private ScheduledExecutorService executor;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        upnpService = mock(UpnpService.class);
        registry = mock(Registry.class);
        when(upnpService.getRegistry()).thenReturn(registry);
        executor = Executors.newSingleThreadScheduledExecutor();
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        server.stop(0);
    }

    private void serveDescriptor(String udn) {
        String body = "<?xml version=\"1.0\"?>"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device><UDN>uuid:" + udn
                + "</UDN></device></root>";
        server.createContext("/device.xml", exchange -> respond(exchange, 200, body));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private StaticDeviceRegistrar registrar(String udn, String url) {
        DeviceSpec spec = DeviceSpec.parse(udn + "|" + url);
        RegistrarSettings settings = new RegistrarSettings(60, 600, 2, 120, 500, 500, 65_536);
        return new StaticDeviceRegistrar(upnpService, List.of(spec), settings, executor);
    }

    @Test
    void refreshesAnAlreadyRegisteredDeviceWithoutReRegistering() {
        serveDescriptor(UDN);
        when(registry.getRemoteDevice(any(), eq(false))).thenReturn(mock(RemoteDevice.class));
        when(registry.update(any())).thenReturn(true);

        StaticDeviceRegistrar registrar = registrar(UDN, baseUrl + "/device.xml");
        registrar.runOnce();

        ArgumentCaptor<RemoteDeviceIdentity> identity = ArgumentCaptor.forClass(RemoteDeviceIdentity.class);
        verify(registry).update(identity.capture());
        verify(registry, never()).addDevice(any(RemoteDevice.class));
        verify(registry, never()).removeDevice(any(RemoteDevice.class));
        assertEquals(600, identity.getValue().getMaxAgeSeconds());
        assertEquals(1, registrar.registeredCount());
    }

    @Test
    void registersNothingWhenTheDescriptorDeclaresAnotherUdn() {
        serveDescriptor("SOMETHING-ELSE-DEVICE");
        StaticDeviceRegistrar registrar = registrar(UDN, baseUrl + "/device.xml");

        registrar.runOnce();

        // The mismatch is detected before the registry is consulted at all.
        verifyNoInteractions(registry);
        assertEquals(0, registrar.registeredCount());
    }

    @Test
    void doesNotRefreshAnUnreachableDevice() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        when(registry.getRemoteDevice(any(), eq(false))).thenReturn(mock(RemoteDevice.class));

        StaticDeviceRegistrar registrar =
                registrar(UDN, "http://127.0.0.1:" + closedPort + "/device.xml");
        registrar.runOnce();
        registrar.runOnce();

        verify(registry, never()).update(any());
        assertEquals(0, registrar.registeredCount());
    }

    @Test
    void doesNotRefreshOnServerError() {
        server.createContext("/device.xml", exchange -> respond(exchange, 503, "busy"));
        when(registry.getRemoteDevice(any(), eq(false))).thenReturn(mock(RemoteDevice.class));

        registrar(UDN, baseUrl + "/device.xml").runOnce();

        verify(registry, never()).update(any());
    }

    @Test
    void closeLeavesTheRegistryAlone() {
        serveDescriptor(UDN);
        StaticDeviceRegistrar registrar = registrar(UDN, baseUrl + "/device.xml");
        registrar.close();
        registrar.runOnce();

        verifyNoInteractions(registry);
    }
@Test
    void rejectsAUrlBaseOnAnotherHostBeforeTouchingTheRegistry() {
        String body = "<?xml version=\"1.0\"?>"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
                + "<URLBase>http://10.9.9.9:1400/</URLBase>"
                + "<UDN>uuid:" + UDN + "</UDN>"
                + "<serviceList><service><SCPDURL>/a.xml</SCPDURL>"
                + "<controlURL>/c</controlURL><eventSubURL>/e</eventSubURL></service></serviceList>"
                + "</device></root>";
        server.createContext("/device.xml", exchange -> respond(exchange, 200, body));

        registrar(UDN, baseUrl + "/device.xml").runOnce();

        verifyNoInteractions(registry);
    }

    @Test
    void rejectsAForeignUrlOfAnEmbeddedDeviceBeforeTouchingTheRegistry() {
        String body = "<?xml version=\"1.0\"?>"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
                + "<UDN>uuid:" + UDN + "</UDN>"
                + "<serviceList><service><SCPDURL>/a.xml</SCPDURL>"
                + "<controlURL>/c</controlURL><eventSubURL>/e</eventSubURL></service></serviceList>"
                + "<deviceList><device><UDN>uuid:EMBEDDED</UDN>"
                + "<serviceList><service><SCPDURL>http://198.51.100.7/x.xml</SCPDURL>"
                + "<controlURL>/c2</controlURL><eventSubURL>/e2</eventSubURL></service></serviceList>"
                + "</device></deviceList></device></root>";
        server.createContext("/device.xml", exchange -> respond(exchange, 200, body));

        registrar(UDN, baseUrl + "/device.xml").runOnce();

        verifyNoInteractions(registry);
    }
}