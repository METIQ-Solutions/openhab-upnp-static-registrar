# Implementation

How the extension works internally, why it is built this way, and everything a maintainer needs.

- [1. Architecture](#1-architecture)
- [2. Why this design](#2-why-this-design)
- [3. Interaction with openHAB and JUPnP](#3-interaction-with-openhab-and-jupnp)
- [4. Component lifecycle (OSGi DS)](#4-component-lifecycle-osgi-ds)
- [5. Registration and descriptor hydration](#5-registration-and-descriptor-hydration)
- [6. Validation](#6-validation)
- [7. Expiry and renewal](#7-expiry-and-renewal)
- [8. Failure handling and retry](#8-failure-handling-and-retry)
- [9. Recovery after restarts](#9-recovery-after-restarts)
- [10. Coexistence with native discovery](#10-coexistence-with-native-discovery)
- [11. Threading and resources](#11-threading-and-resources)
- [12. Security design](#12-security-design)
- [13. JUPnP API contract](#13-jupnp-api-contract)
- [14. Compatibility](#14-compatibility)
- [15. Build](#15-build)
- [16. Testing strategy](#16-testing-strategy)
- [17. Release process](#17-release-process)

---

## 1. Architecture

```mermaid
flowchart LR
    subgraph config["configuration"]
        CFG["com.metiq.openhab.upnp.registrar.cfg<br/>devices=udn|descriptor-url"]
    end

    subgraph bundle["openHAB static UPnP registrar (this bundle)"]
        COMP["UpnpRegistrarComponent<br/>(DS component, PID-bound)"]
        REG["StaticDeviceRegistrar<br/>reconcile loop"]
        FETCH["DescriptorFetcher<br/>fetch + parse + validate"]
        POLICY["ServiceUrlPolicy<br/>host restriction"]
    end

    subgraph oh["openHAB runtime"]
        JUPNP["JUPnP UpnpService<br/>(provided by openHAB)"]
        REGISTRY["JUPnP Registry"]
        BINDING["binding (sonos, upnpcontrol, ...)"]
        THING["Thing / channels / Items"]
    end

    subgraph dev["device on another subnet"]
        DESC["device description<br/>(XML)"]
        SVC["service descriptions,<br/>control + event URLs"]
    end

    CFG --> COMP
    COMP --> REG
    REG -->|"GET descriptor"| FETCH
    FETCH -->|"HTTP"| DESC
    FETCH --> POLICY
    REG -->|"getRemoteDevice / update"| REGISTRY
    REG -->|"RetrieveRemoteDescriptors"| JUPNP
    JUPNP -->|"hydrate"| SVC
    JUPNP --> REGISTRY
    BINDING -->|"isRegistered(udn)"| REGISTRY
    BINDING -->|"SOAP over HTTP"| SVC
    BINDING --> THING
```

The bundle sits **below** the bindings. It never talks to a Thing, an Item or a binding: it only
places devices into the registry that every UPnP consumer in openHAB already consults.

## 2. Why this design

Alternatives that were considered and rejected:

| Alternative | Why not |
|---|---|
| **Patch the binding** (add an `ipAddress` option to, say, the Sonos binding) | Produces a patched openHAB installation, must be re-applied on every upgrade, and only fixes one binding. The problem is in the shared UPnP layer, not in one binding. |
| **Implement an own UPnP stack** in the extension | A second stack means a second registry, second event subscriptions and second HTTP client — and every binding would still consult openHAB's registry. Duplicating the stack solves nothing. |
| **SSDP relay / multicast repeater** | Requires an extra host on both segments, forwards *all* SSDP between trust zones (a discovery amplifier), and still does not solve event delivery. |
| **Own HTTP callback server** for GENA | The callback belongs to JUPnP's subscription bookkeeping; a parallel server would have to reimplement subscription state and could not deliver events into the binding's handler. |
| **Static registration into JUPnP's registry** (chosen) | Uses what openHAB already runs, requires no patched component, no extra host, no network change, and gains bindings (including future ones) automatically. |

Two consequences follow from the choice, and both are documented as limitations rather than solved
locally:

- service admission still depends on a correct UDN in the binding's configuration;
- event delivery still goes through JUPnP's callback servlet on openHAB's HTTP port.

## 3. Interaction with openHAB and JUPnP

`UpnpIOService.isRegistered(udn)` — used by every UPnP binding to decide whether a Thing can go
`ONLINE` — is a lookup in JUPnP's registry. A device that is in the registry is indistinguishable
from one that arrived over SSDP:

- `Registry.getRemoteDevice(udn, false)` returns it;
- its services, control URLs and SCPD URLs are already hydrated;
- event subscriptions are created by JUPnP exactly as for a discovered device.

The bundle therefore needs exactly three JUPnP entry points: the registry, a synthetic
`RemoteDeviceIdentity`, and `RetrieveRemoteDescriptors` (the same protocol class SSDP uses). It never
calls `Registry.addDevice` directly: hydration goes through the framework's own path so the device
state machine is identical to a discovered device.

## 4. Component lifecycle (OSGi DS)

```java
@Component(service = {}, immediate = true,
           configurationPid = UpnpRegistrarComponent.CONFIGURATION_PID,
           configurationPolicy = ConfigurationPolicy.REQUIRE)
```

- `ConfigurationPolicy.REQUIRE` — without the PID there is no component instance at all. An
  installation that has not been configured has literally no effect on the UPnP stack.
- The `UpnpService` reference is `MANDATORY` and `STATIC`. DS therefore
  - refuses to activate until JUPnP exists, and
  - deactivates and reactivates the component when the JUPnP service goes away and returns —
    which is exactly the recovery path after a JUPnP bundle restart or refresh.
- `activate()` parses and validates the whole configuration **before** creating any state. A single
  invalid entry disables the component and logs one `ERROR`: a partial device set is never
  registered.
- `deactivate()` cancels the ticker and shuts down the executor. It deliberately **does not remove
  anything from the registry**: a shutdown of this bundle must never disturb devices that SSDP
  discovered.

## 5. Registration and descriptor hydration

Per device, on every reconciliation tick:

```text
fetch descriptor (bounded, redirects refused)
  ├─ UDN mismatch  ──────────────► log ERROR, back off, register nothing
  ├─ foreign URL   ──────────────► log ERROR, back off, register nothing
  └─ ok
        ├─ not in registry ─────► new RemoteDeviceIdentity(udn, ttl, descriptorUrl, null, null)
        │                          → RetrieveRemoteDescriptors(upnpService, device).run()
        │                          → re-check service URLs → remove if foreign
        └─ in registry ─────────► registry.update(identity)   // expiry only
```

The difference between the two branches matters:

- **first registration** fetches the descriptor and every service description, which is what makes
  the device usable by a binding;
- **renewal** calls `Registry.update(identity)`, which only refreshes the expiry. It does **not**
  re-fetch service descriptions, so existing services, control URLs and **GENA subscriptions are
  preserved**. Renewing with a full re-retrieval would drop event subscriptions every few minutes.

`Registry.update()` returns `false` if the entry vanished between the lookup and the update; the
registrar then falls back to a full registration.

A device whose address changed is handled by the same mechanism: `update()` compares the descriptor
host with the registered one and re-creates the device when they differ, keeping the UDN.

## 6. Validation

`DescriptorFetcher` runs **before** JUPnP sees anything:

| Check | Reason |
|---|---|
| `http`/`https` scheme, host present, no user info, no fragment | only well-formed absolute URLs are accepted from configuration |
| connect and read timeouts, bounded body size | a hostile or broken device cannot stall or exhaust the registrar |
| redirects refused (`setInstanceFollowRedirects(false)`, non-200 rejected) | a redirect could move the fetch to another host |
| DTDs, external general/parameter entities and XInclude disabled, secure processing on | XXE and entity-expansion attacks |
| descriptor must contain `<UDN>` | a document without a UDN cannot be matched to the configured device |
| declared UDN must equal the configured UDN | the address must still belong to that device |
| `<URLBase>`, and every `SCPDURL`/`controlURL`/`eventSubURL` of **every** `<service>` (including embedded devices) resolved and host-checked | a device must not be able to point openHAB at an unrelated host |

`ServiceUrlPolicy.staysOnHost` accepts absent and relative references (they resolve against the
descriptor URL, so they cannot leave the host) and rejects absolute URLs on another host, including
protocol-relative references such as `//other/x`.

After hydration the same rule is re-applied to the services JUPnP actually parsed. If any of them
left the host, the device is removed again — defence in depth against
[time-of-check / time-of-use](#122-remaining-limitations).

## 7. Expiry and renewal

Two independent timers:

- `refreshIntervalSeconds` (default 300) — how often a healthy device's entry is renewed;
- `registryTtlSeconds` (default 1800) — the lifetime baked into `RemoteDeviceIdentity`.

The constructor enforces `refreshIntervalSeconds * 2 <= registryTtlSeconds`, so a healthy device is
always renewed at least twice per lifetime. Renewal is cheap: one descriptor fetch plus
`Registry.update()`.

If JUPnP ever finds an expired entry, the device disappears from the registry and the binding's Thing
goes `OFFLINE` — which is the correct outcome for a device that stopped answering.

## 8. Failure handling and retry

- Any failure increments a per-device counter and computes
  `backoff = min(maxBackoffSeconds, refreshIntervalSeconds << failures)`.
- The first failure of a running streak logs a `WARN`; subsequent ones log at `DEBUG`. A device that
  is unplugged does not produce a warning storm.
- After `failureThreshold` consecutive failures the extension **stops renewing** that device. Its
  registry entry then expires naturally instead of being kept alive forever — this is what prevents
  an unreachable device from sitting in the registry forever.
- Success resets the counter and logs `… is available at …` when the device returns.
- A `RuntimeException` inside a tick is caught and logged; the scheduled task never dies.

## 9. Recovery after restarts

| Event | What happens |
|---|---|
| JUPnP bundle restart / refresh | DS unbinds → component deactivates (`registrar stopped`) → on return, activates again and re-registers every device |
| openHAB restart | The bundle is loaded from the OSGi bundle cache at start-up; DS activates as soon as JUPnP is available; all devices are registered again from the configuration |
| Device reboot | The descriptor fetch fails for a while, backoff applies, the device is re-registered when it answers |
| Device replaced (new UDN) | Fail closed: registration stops until the configuration is corrected |

This was verified in a production installation: a full container restart restored all registrations
without any manual step (`Static UPnP registrar started with 4 device(s)`) and the devices survived
several TTL windows.

## 10. Coexistence with native discovery

- The registrar only ever *adds* entries and renews entries it created.
- A device that is also discovered over SSDP is not duplicated: the registry is keyed by UDN, and
  `getRemoteDevice(udn)` finds the existing entry, so the reconcile loop takes the renewal path.
- Removal on shutdown is deliberately not implemented, so stopping or uninstalling the bundle cannot
  affect a natively discovered device.
- If a device is reachable by SSDP as well, nothing conflicts: whichever path registered the UDN
  first wins, and both keep it alive.

## 11. Threading and resources

- One single-threaded `ScheduledExecutorService` per component, with daemon threads named
  `upnp-static-registrar-N`.
- The ticker runs every **5 seconds** but only evaluates per-device deadlines; a device is contacted
  at most once per `refreshIntervalSeconds`. The 5-second tick keeps the reaction to a configuration
  change or a recovered device prompt without hammering anything.
- Descriptor fetches are synchronous on that single thread, bounded by the configured timeouts. With
  many devices this serialises fetches, which is intentional: it keeps the load predictable and
  avoids a thundering herd when a router comes back.
- Shutdown cancels the future and calls `shutdownNow()`; no thread outlives the component, and no
  file, socket or registry entry is left behind.

## 12. Security design

### 12.1 Properties

- No listener, no HTTP server, no port is opened by this bundle.
- No credential is read, stored or transmitted. Descriptor URLs with user information are rejected.
- Only administrator-written configuration is trusted; there is no remote configuration path.
- The failure mode of every validation is *register nothing*, never *register anyway*.

### 12.2 Remaining limitations

- **Time-of-check / time-of-use.** JUPnP retrieves the descriptor again after our validation. A device
  that serves a benign descriptor during validation and a hostile one during JUPnP's retrieval can
  still make openHAB fetch a service description (and later control) from another host. The
  post-registration check removes the device, but the request has happened. Closing this needs a
  change inside JUPnP.
- **Redirects during JUPnP's retrieval.** Refused on our fetch, not on JUPnP's.
- **Callback exposure.** Event delivery still requires devices to reach openHAB's HTTP port. The
  registrar neither causes nor solves that; see `docs/usage.md` section 11.
- **No rate limiting on our side.** Backoff bounds our own request rate, but a device that answers
  slowly will consume the single tick thread for up to its timeout.

## 13. JUPnP API contract

Everything the bundle needs from JUPnP, and nothing else:

| API | Used for |
|---|---|
| `org.jupnp.UpnpService#getRegistry()` | access to the registry openHAB owns |
| `org.jupnp.registry.Registry#getRemoteDevice(UDN, boolean)` | duplicate detection |
| `org.jupnp.registry.Registry#update(RemoteDeviceIdentity)` | expiry renewal without disruption |
| `org.jupnp.registry.Registry#removeDevice(RemoteDevice)` | reject a device whose service URLs left the host |
| `org.jupnp.model.meta.RemoteDeviceIdentity(UDN, Integer, URL, byte[], InetAddress)` | synthetic identity (TTL, descriptor URL) |
| `org.jupnp.model.meta.RemoteDevice(RemoteDeviceIdentity)` | stub device passed to the retrieval protocol |
| `org.jupnp.protocol.RetrieveRemoteDescriptors(UpnpService, RemoteDevice)#run()` | descriptor retrieval and hydration |
| `org.jupnp.model.types.UDN(String)` | UDN value type |
| `org.jupnp.model.meta.RemoteService#getDescriptorURI/getControlURI/getEventSubscriptionURI` | post-hydration URL re-check |
| `org.jupnp.model.ValidationException` | identity rejection handling |

These are public classes but, per JUPnP's own javadoc, some are "called internally by the UPnP
discovery protocol". They are therefore a **pinned contract**: the import range is `[3.0,5)` and the
compatibility matrix in the README records which versions are tested.

The manifest also requires `osgi.extender;osgi.component` (DS) and `osgi.ee;JavaSE=21`.

## 14. Compatibility

| openHAB | JUPnP | Tested | Notes |
|---|---|---|---|
| 5.2.4 | 3.0.4 | **yes** | unit + integration tests, container installation test, production acceptance |
| 5.2.x other | 3.0.4 | expected | same JUPnP; no separate verification |
| 5.3.x | 4.0.0.Mx | **no** | import range allows it; the JUPnP 4 API surface has not been verified |

When a new JUPnP major appears:

1. `./mvnw clean verify -Djupnp.version=<version>` — the unit and integration tests exercise the real
   JUPnP classes, so a removed or changed API fails the build;
2. widen the import range only after that passes;
3. run `scripts/openhab-integration-test.sh` against the matching openHAB container image;
4. update the matrix in the README and this table. Never mark a version "verified" without a run.

## 15. Build

```sh
./mvnw clean verify                 # compile, test, manifest + DS validation
./mvnw clean package                # the release JAR
./mvnw -Djupnp.version=3.0.4 test   # test against a specific JUPnP version
```

Requirements: JDK 21+ and Maven 3.9+ (the wrapper provides Maven). The build is **reproducible**:
`project.build.outputTimestamp` is fixed, so two clean builds of the same source on the same
JDK produce byte-identical JARs (checked in CI on every change). Different JDKs produce
different bytes, so compare artifacts that were built with the same toolchain.

The `bnd-maven-plugin` generates the manifest, the DS descriptor and the metatype from the
annotations. `-dsannotations: *` is mandatory — with `true` bnd silently produces **no** component
descriptor at all, which is the defect `BundleLayoutTest` now guards against.

## 16. Testing strategy

| Layer | What it proves |
|---|---|
| Unit tests (46) | configuration parsing, UDN normalisation, settings validation, URL policy, descriptor fetching and parsing (including XXE, redirects, oversize, timeouts), registrar decisions (registration, renewal, mismatch, failures, shutdown) |
| `BundleLayoutTest` (4) | the built artifact: symbolic name, version, license, `Service-Component` header, existing DS descriptor, mandatory JUPnP import, no embedded third-party classes |
| `JupnpIntegrationTest` (3) | against a **real** `UpnpServiceImpl`: a device unreachable by SSDP but reachable by descriptor ends up in the real registry with services hydrated; a second renewal does not re-fetch service descriptions; a mismatched UDN and a foreign service URL are refused |
| `scripts/openhab-integration-test.sh` | a **fresh openHAB container**: the bundle is installed the documented way (jar in `addons/`, `.cfg` in `services/`), activates by itself, registers a fixture device, survives a renewal window, and recovers after a container restart |
| CI | everything above on JDK 21 and 25, plus reproducibility and an explicit no-embedding check |

The fixture (`test/fixture.py`) is a small UPnP MediaRenderer: it serves a device descriptor, SCPDs,
accepts SOAP control calls, handles `SUBSCRIBE`/`UNSUBSCRIBE` and can push `NOTIFY`.

## 17. Release process

1. Update `CHANGELOG.md` and the version in `pom.xml`.
2. `./mvnw clean verify` locally; the integration script needs Docker.
3. Commit, tag `vX.Y.Z`, push the tag.
4. The `release` workflow builds the JAR on the tag, computes the SHA-256, and publishes a GitHub
   release with the JAR, the checksum and the notes taken from `CHANGELOG.md`.
5. Never reuse a version for a changed artifact: the version is embedded in `Bundle-Version` and in
   the file name.

The release workflow does not build anything that CI has not already validated: it runs the same
`verify` before packaging.
