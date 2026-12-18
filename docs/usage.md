# Usage guide

Everything you need to install, configure, verify, troubleshoot and remove the static UPnP
registrar.

- [1. What problem it solves](#1-what-problem-it-solves)
- [2. Typical use cases](#2-typical-use-cases)
- [3. Prerequisites and supported versions](#3-prerequisites-and-supported-versions)
- [4. Installing the extension](#4-installing-the-extension)
- [5. Configuration](#5-configuration)
- [6. Finding a device's UDN and descriptor URL](#6-finding-a-devices-udn-and-descriptor-url)
- [7. Examples](#7-examples)
- [8. Using existing Things and discovering new ones](#8-using-existing-things-and-discovering-new-ones)
- [9. Firewall requirements](#9-firewall-requirements)
- [10. UPnP event delivery (GENA)](#10-upnp-event-delivery-gena)
- [11. Security considerations](#11-security-considerations)
- [12. Verifying that it works](#12-verifying-that-it-works)
- [13. Logging and troubleshooting](#13-logging-and-troubleshooting)
- [14. Updating, uninstalling and rolling back](#14-updating-uninstalling-and-rolling-back)
- [15. Known limitations](#15-known-limitations)

---

## 1. What problem it solves

openHAB finds UPnP devices with **SSDP**: it multicasts a search to `239.255.255.250:1900` and
every device on the same layer-2 segment answers. Multicast does not cross a router, so if a
device lives on another VLAN or subnet, openHAB simply never hears from it — even when a `curl` to
the device from the openHAB host works perfectly.

The result looks like a broken binding: the device is reachable, its web interface works, but the
binding says *"The UPnP device … is not yet registered"* and the Thing stays `OFFLINE`. It never
becomes `ONLINE`, no matter how often you rescan.

The static UPnP registrar closes that gap without touching the network design:

1. you tell the extension where the device is (its UDN and the URL of its UPnP device descriptor);
2. the extension fetches and validates that descriptor;
3. it places the device into the JUPnP registry that openHAB already uses.

From that point on, openHAB treats the device exactly as if it had been discovered over SSDP. The
binding is not modified, no Thing is recreated, and no relay or extra host is needed.

> **Two different things.** Registration (this extension) makes openHAB *know* the device, so it can
> call it: state reads, `PLAY`, volume, mute and so on all work. **Event delivery** (GENA) is
> separate: the device pushes state changes *to* openHAB over HTTP, and that requires the device to
> be able to reach the openHAB HTTP port. See [section 10](#10-upnp-event-delivery-gena).

---

## 2. Typical use cases

- **Segmented IoT network.** Speakers, TVs, media receivers and smart-home gateways are isolated on
  an IoT VLAN; openHAB runs on the trusted network.
- **Guest or vendor network separation.** Devices that must not live on the main LAN, but must
  still be controlled by openHAB.
- **Multiple subnets in one installation.** A second building, a garage or a garden room reachable
  only through a router.
- **Firewall policy without multicast.** You deliberately disable multicast forwarding but still
  allow the specific unicast flows a device needs.
- **Devices that do not answer SSDP reliably** even on the same segment — for example devices with
  a broken multicast stack or an IGMP-snooping switch that filters their announcements.

---

## 3. Prerequisites and supported versions

| Requirement | Details |
|---|---|
| openHAB | 5.2.x — **verified** with 5.2.4. openHAB 5.3.x is expected to work but is **not yet verified** |
| JUPnP | 3.0.4 — the version openHAB 5.2.4 ships. The bundle accepts the range `[3.0,5)` |
| Java | 21 or newer (the bundle is compiled for Java 21) |
| A UPnP transport | the JUPnP bundles must already be installed. Installing any binding that uses UPnP (for example `upnpcontrol`, `sonos`, or `hue`) causes openHAB to install them |
| Routing | openHAB must be able to reach the device's HTTP port (normally `1400` for Sonos, `80`/`49152` for many others) |

> The extension registers devices **in the UPnP layer**. The binding that talks to the device must
> still be installed: this extension does not replace `sonos`, `upnpcontrol` or any other binding.

---

## 4. Installing the extension

### 4.1 Download

Take `openhab-upnp-static-registrar-<version>.jar` from the
[Releases page](../../releases). Each release publishes the JAR, its `SHA-256` checksum and the
supported openHAB/JUPnP versions.

Verify the download (recommended):

```sh
sha256sum -c openhab-upnp-static-registrar-<version>.jar.sha256
```

### 4.2 Where the files go

The extension needs exactly two files: the JAR in the `addons` directory, and a configuration file in
`services`.

| Installation | `addons` directory | `services` directory |
|---|---|---|
| Linux package / openHABian | `/usr/share/openhab/addons` | `/etc/openhab/services` |
| Manual install (any OS) | `<openhab>/addons` | `<openhab>/conf/services` |
| Windows (installer/service) | `C:\openHAB\addons` | `C:\openHAB\conf\services` |
| Docker (`openhab/openhab`) | `/openhab/addons` | `/openhab/conf/services` |

On a package or Docker installation the directories are owned by the `openhab` user; copy as root and
make sure the files stay readable by that user.

### 4.3 Linux / openHABian

```sh
sudo cp openhab-upnp-static-registrar-<version>.jar /usr/share/openhab/addons/
sudo chown openhab:openhab /usr/share/openhab/addons/openhab-upnp-static-registrar-<version>.jar
sudo nano /etc/openhab/services/com.metiq.openhab.upnp.registrar.cfg
sudo systemctl restart openhab
```

### 4.4 Windows

```powershell
Copy-Item openhab-upnp-static-registrar-<version>.jar C:\openHAB\addons\
New-Item -ItemType File C:\openHAB\conf\services\com.metiq.openhab.upnp.registrar.cfg
notepad C:\openHAB\conf\services\com.metiq.openhab.upnp.registrar.cfg
Restart-Service openhab
```

### 4.5 Docker

Add the files through the volumes you already mount:

```yaml
services:
  openhab:
    image: openhab/openhab:5.2.4
    volumes:
      - ./conf:/openhab/conf
      - ./userdata:/openhab/userdata
      - ./addons:/openhab/addons
```

```sh
cp openhab-upnp-static-registrar-<version>.jar ./addons/
cp com.metiq.openhab.upnp.registrar.cfg ./conf/services/
docker compose restart openhab
```

**Copy the JAR while openHAB is stopped, or restart after copying.** Dropping a custom JAR into
`addons/` while openHAB is already running is not reliable — the directory is scanned at start-up.
Restarting is always correct.

### 4.6 Confirming the bundle is present

After the restart the bundle must be `Active`. With the Karaf console
(`ssh -p 8101 openhab@localhost`, or `docker exec -it openhab /openhab/runtime/bin/client`):

```text
openhab> bundle:list -t 1000 | grep -i "UPnP registrar"
```

Bundle ids above 50 are hidden by default, which is why `-t 1000` is used. Alternatively look for
`com.metiq.openhab.upnp.registrar` in `openhab.log`.

---

## 5. Configuration

### 5.1 The configuration file

```
$OPENHAB_CONF/services/com.metiq.openhab.upnp.registrar.cfg
```

The PID is `com.metiq.openhab.upnp.registrar`: the file name must match it exactly, or the component
will not be activated. Changes are picked up while openHAB runs; a restart is not required.

The file is optional in the sense that openHAB starts without it — but without it nothing is
registered.

### 5.2 Syntax

Every line is `<key>=<value>`. Comment lines start with `#`.

```ini
# One or more devices. Each entry is <udn>|<descriptor-url>.
devices=DEVICE-UDN|http://192.0.2.10:1400/xml/device_description.xml

# Several devices: comma-separate them, or repeat the key (array form).
# devices=UDN-ONE|http://192.0.2.10/desc.xml,UDN-TWO|http://192.0.2.11/desc.xml

# Optional tuning — these are the defaults.
refreshIntervalSeconds=300
registryTtlSeconds=1800
failureThreshold=2
maxBackoffSeconds=900
connectTimeoutMillis=5000
readTimeoutMillis=10000
maxDescriptorBytes=1048576
```

### 5.3 Parameters

| Key | Default | Range | Meaning |
|---|---|---|---|
| `devices` | *(none)* | — | Device list. Each entry is `<udn>|<descriptor-url>`. Repeat the key or comma-separate for several devices |
| `refreshIntervalSeconds` | `300` | 5 … 86400 | How often each healthy device's registry entry is renewed. Must be **at most half** of `registryTtlSeconds` |
| `registryTtlSeconds` | `1800` | 60 … 86400 | Lifetime of a registry entry. A device that stops answering expires after this |
| `failureThreshold` | `2` | 1 … 10 | Consecutive failures after which the extension stops renewing the entry so it can expire |
| `maxBackoffSeconds` | `900` | 10 … 86400 | Upper bound of the retry backoff while a device is unreachable. Must be at least `refreshIntervalSeconds` |
| `connectTimeoutMillis` | `5000` | 500 … 60000 | TCP connect timeout for the descriptor request |
| `readTimeoutMillis` | `10000` | 500 … 60000 | Read timeout for the descriptor request |
| `maxDescriptorBytes` | `1048576` | 1024 … 8388608 | Largest descriptor body accepted |

### 5.4 The device entry

`<udn>|<descriptor-url>`

- **UDN** — the device's unique identifier. The `uuid:` prefix is optional and is stripped. Allowed
  characters: letters, digits, `.`, `_`, `:`, `-`.
- **descriptor-url** — absolute `http` or `https` URL of the device's UPnP device description.
  It must have a host, must not contain user information (`user:pass@`), and must not carry a
  fragment (`#…`).

Each UDN may appear only once. An invalid entry disables the whole component — the extension does not
half-register a device set. The error is logged once, with the reason.

### 5.5 Why the extension validates so much

Failing closed is deliberate:

- the descriptor must declare the configured UDN, otherwise the address no longer belongs to the
  device you intended (DHCP reshuffle, replaced hardware) and nothing is registered;
- every `SCPDURL`, `controlURL` and `eventSubURL` in the descriptor — including those of embedded
  devices — must stay on the configured host, otherwise openHAB could be made to contact an
  unrelated host;
- redirects are refused and DTDs/external entities are rejected when the descriptor is fetched.

If a device violates any of these rules, the extension logs what it refused and why, and registers
nothing. That is intentional.

---

## 6. Finding a device's UDN and descriptor URL

Both are in the device descriptor, which every UPnP device serves over plain HTTP.

### 6.1 The descriptor URL

Open the device's description URL in a browser or with `curl`. Common layouts:

| Device | Descriptor URL |
|---|---|
| Sonos | `http://<ip>:1400/xml/device_description.xml` |
| Most other UPnP devices | the `LOCATION` header of their SSDP response, usually `http://<ip>:<port>/rootDesc.xml` |
| Some routers and media servers | `http://<ip>/description.xml` or `http://<ip>:49152/description.xml` |

To learn it from SSDP on a machine that *can* see the device:

```sh
# Linux; adjust the interface/address that should send the probe
echo -e 'M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: "ssdp:discover"\r\nMX: 2\r\nST: ssdp:all\r\n\r\n' \
  | timeout 5 socat - UDP4-DATAGRAM:239.255.255.250:1900,broadcast | grep -i LOCATION
```

### 6.2 The UDN

In the descriptor, look for `<UDN>` inside `<device>`:

```xml
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <UDN>uuid:2fac1234-31f8-11b4-a222-08002b34c003</UDN>
    ...
```

Or with a one-liner:

```sh
curl -s http://192.0.2.10:1400/xml/device_description.xml | grep -o '<UDN>[^<]*</UDN>' | head -1
```

Use the UDN **without** the `uuid:` prefix if you prefer; both forms are accepted.

> **Important:** the UDN must be the device's own, top-level UDN — not the UDN of an embedded
> device. Use the first `<UDN>` in the document.

---

## 7. Examples

### 7.1 Sonos players on a segmented network

Sonos is the most common reason people need this extension: speakers are frequently moved to an IoT
VLAN and speak UPnP only.

```ini
# One entry per player. Values below are examples — use your own.
devices=RINCON_00000000000001400|http://192.0.2.11:1400/xml/device_description.xml,RINCON_00000000000002400|http://192.0.2.12:1400/xml/device_description.xml,RINCON_00000000000003400|http://192.0.2.13:1400/xml/device_description.xml

refreshIntervalSeconds=60
registryTtlSeconds=300
maxBackoffSeconds=300
failureThreshold=2
connectTimeoutMillis=3000
readTimeoutMillis=5000
```

Notes for Sonos:

- Give every player a **DHCP reservation**; the configuration points at fixed addresses. If an
  address changes, update the entry — or let the entry fail closed and fix it.
- In a **stereo pair**, the second player is an invisible group member that emits no discovery
  traffic of its own. Register it explicitly as well; its UDN is its own.
- Disable SonosNet if the players are wired, so that discovery behaviour is predictable.
- The `sonos` binding must be installed. Existing Things keep working: the extension only makes the
  device reachable to the binding.
- A player that changes IP address is handled: the registry entry is re-created for the new address
  (the UDN is stable across the change).

### 7.2 Any other UPnP device

```ini
# A generic MediaRenderer.
devices=uuid:2fac1234-31f8-11b4-a222-08002b34c003|http://192.0.2.20:49152/description.xml

# A device that needs a longer descriptor timeout.
devices=uuid:2fac1234-31f8-11b4-a222-08002b34c004|http://192.0.2.21/rootDesc.xml
connectTimeoutMillis=8000
readTimeoutMillis=15000
```

Nothing in the extension is vendor-specific: any device that publishes a UPnP device descriptor with
a UDN works. The binding you then use to control it is a separate decision.

---

## 8. Using existing Things and discovering new ones

### 8.1 Existing Things

This is the normal case after a network change: the Things already exist and have lost their device.

1. Install the extension and configure the device.
2. Restart openHAB (or wait for the binding to retry — a Sonos player, for example, retries every 60
   seconds).
3. The existing Thing goes `ONLINE`. Its UID, channels, Item links and rules are untouched, because
   nothing about the Thing changes — only the UPnP registry it resolves against.

Never delete and re-create a Thing to "fix" this: the Thing UID is what your Items and rules
reference.

### 8.2 New devices

Once a device is registered it appears in openHAB's discovery results exactly as if it had answered
SSDP, so **Add Thing → Scan** in the UI finds it and you create the Thing normally.

If a binding does not offer discovery, add the Thing manually and use the UDN the extension
registered.

### 8.3 One Thing per UDN

If you created a troubleshooting Thing with the same UDN as an existing one, disable or delete one of
them. Two Things owning one UDN split event delivery unpredictably: commands appear to work while
state feedback lands on the other Thing.

---

## 9. Firewall requirements

Two directions, two different purposes:

| Direction | Port | Purpose | Needed for |
|---|---|---|---|
| openHAB → device | device HTTP port (Sonos: **1400/tcp**) | descriptor fetch, SOAP control | **always** — without it the extension cannot register anything and control cannot work |
| device → openHAB | openHAB HTTP port (**8080/tcp**) | GENA `NOTIFY` callbacks | only if you want push-style state updates |

Minimal policy: allow openHAB to reach `<device>:1400` and the device to reach nothing. Registration
and control work; states update when openHAB asks (`REFRESH`) or when you send a command.

If you also want live state feedback, allow the devices — **individually, by source address** — to
reach `openHAB:8080` with the `NOTIFY` method on `/upnpcallback/…`. See the next section, and read the
security section before doing that.

---

## 10. UPnP event delivery (GENA)

### 10.1 What GENA is

After a device is registered, openHAB subscribes to its event services (`SUBSCRIBE`, outbound from
openHAB to the device). The device then pushes changes back to openHAB with an HTTP **`NOTIFY`** to
the callback URL it received in the subscription — normally

```text
http://<openhab-host>:8080/upnpcallback/dev/<udn>/svc/<service>/event/cb
```

`NOTIFY` — not `POST`. A firewall rule that only permits `POST` will not work.

### 10.2 What works without it

| Capability | Without inbound `NOTIFY` | With inbound `NOTIFY` |
|---|---|---|
| Thing `ONLINE` | yes | yes |
| `PLAY`, `PAUSE`, `STOP`, volume, mute | yes | yes |
| Commands issued from openHAB update the Item | yes | yes |
| Changes made elsewhere (app, hardware buttons) appear in openHAB | **no** | yes |
| `REFRESH` returns the device value | yes | yes |

So without GENA the installation is a working **control-only** integration. It is a perfectly valid
initial deployment; you simply do not see the physical world change until something refreshes.

### 10.3 The known JUPnP 3.0.4 callback defect

**This is an upstream JUPnP defect, not a defect of this extension.**

In JUPnP 3.0.4 the callback servlet is registered through a `static` singleton that keeps the *first*
`HttpService` it ever saw. When openHAB's HTTP runtime restarts — which installing an add-on at
runtime does — the servlet ends up registered on a stopped service or is skipped entirely, while
JUPnP still logs `Registering UPnP callback servlet as /upnpcallback`.

The symptom is precise: the device sends `NOTIFY` to `/upnpcallback/…` and receives
`HTTP/1.1 501 Not Implemented`, as though the path did not exist. Commands keep working, which makes
it look like a binding or network problem.

Diagnosis: a `NOTIFY` to an unknown `/upnpcallback/...` path should answer `404` (registered, no such
subscription). `501` means the servlet is not registered.

Workaround, until openHAB ships JUPnP 4:

```text
openhab> bundle:refresh org.jupnp
```

A `bundle:refresh` recreates the classloader and re-registers the servlet. `bundle:restart org.jupnp`
does **not** work — the static singleton survives a restart. Verify after the refresh that a `NOTIFY`
to an unknown path answers `404` rather than `501`.

The upstream fix binds the adapter to its own provider instance and ships in JUPnP 4.0.0.M1 and later
(openHAB 5.3.0.M5+). This extension is unaffected in every other way: registration, renewal and
control do not depend on the callback servlet.

---

## 11. Security considerations

### 11.1 Principle

The extension adds no attack surface of its own: no listener, no API, no credential, no scheduled
network access to anything you did not configure. Its security boundary is the configuration file,
which only administrators can write.

### 11.2 Allowing access to openHAB's HTTP port

The only security-relevant decision you make is the GENA firewall rule. If devices on an untrusted
network can reach openHAB's HTTP port, they can reach the **whole** web tier, not just the callback.

Therefore:

- **Restrict the rule by source address** — one rule per device, never a whole subnet.
- **Permit only what is needed**: `NOTIFY` to `/upnpcallback/` on TCP 8080.
- **Keep openHAB's implicit user role disabled.** Check it before adding the rule:

  ```text
  openhab> config:list "(service.pid=org.openhab.restauth)"
  ```

  `implicitUserRole = false` is what you want. With it enabled, an unauthenticated caller is given
  the user role and can read and command **every Item** — turning a callback rule into
  unauthenticated control of the whole installation.
- `trustedNetworks` must stay loopback-only (`127.0.0.1/32`) for the same reason.

With those settings, a device that reaches port 8080 receives `401` for the REST API; only the
callback path answers. That has been verified, but it is still a residual risk: the device can reach
the login page and static assets, and nothing rate-limits authentication attempts.

If you are not comfortable with that, do not add the rule. Running without GENA is supported and
documented in [section 10.2](#102-what-works-without-it).

### 11.3 Device identity

A device is trusted to answer on the host you configured. The extension verifies that the descriptor
declares the expected UDN and that every service URL stays on that host, so a misconfigured or
compromised device cannot redirect openHAB to a third party — see the residual cases in
[SECURITY.md](../SECURITY.md).

---

## 12. Verifying that it works

### 12.1 The log

By default openHAB logs at `WARN`, so the extension's `INFO` lines are not written. Raise the logger
temporarily — add this to `$OPENHAB_USERDATA/etc/log4j2.xml` next to the other `<Logger>` entries:

```xml
<Logger level="INFO" name="com.metiq.openhab.upnp.registrar"/>
```

Restart openHAB, then in `openhab.log`:

```text
Static UPnP registrar started with 2 device(s), refresh 300s, TTL 1800s.
Registering static UPnP device RINCON_00000000000001400 from http://192.0.2.11:1400/xml/device_description.xml
Static UPnP device RINCON_00000000000001400 is available at http://192.0.2.11:1400/xml/device_description.xml
```

Remove the logger line again afterwards; `WARN` is the intended production level.

### 12.2 The Things

The Thing that previously said *"not yet registered"* goes `ONLINE` within one binding refresh cycle
(Sonos: 60 seconds). Its `ipAddress` property shows the configured address.

### 12.3 What to check when it looks fine but nothing works

| Symptom | Check |
|---|---|
| Thing `ONLINE`, commands work, state never changes | GENA — see [section 10](#10-upnp-event-delivery-gena) |
| Thing `ONLINE` but `ipAddress` is stale | the binding has not re-read the device: send a `REFRESH` command to a channel |
| Two Things for one device | disable or delete one — see [section 8.3](#83-one-thing-per-udn) |

---

## 13. Logging and troubleshooting

### 13.1 Reading the messages

| Message | Meaning |
|---|---|
| `Static UPnP registrar started with N device(s)` | component activated and accepted the configuration |
| `Static UPnP registrar is disabled because its configuration is invalid: …` | the configuration was rejected as a whole; fix the entry named in the message |
| `Static UPnP registrar has no configured devices; nothing to do.` | the file is present but `devices` is empty |
| `Registering static UPnP device <udn> from <url>` | first registration of that device |
| `Static UPnP device <udn> is available at <url>` | the device answered again after a failure |
| `Static UPnP device <udn> is unavailable: … Retrying in Ns.` | the device could not be reached; backoff applied |
| `Refusing to register <udn>: the descriptor at … declares UDN '<other>'` | address and UDN disagree — wrong device or wrong address |
| `Refusing to register <udn>: its descriptor advertises a URL outside <host>` | the descriptor points somewhere else; refused before anything was fetched |
| `Refusing <udn>: a service URL points outside <host>. The registration was removed.` | same problem, detected after JUPnP hydrated the device; the entry was removed |

### 13.2 Common problems

**Nothing happens at all.** The file name does not match the PID. It must be
`com.metiq.openhab.upnp.registrar.cfg` in the `services` directory.

**`Could not resolve module: com.metiq.openhab.upnp.registrar` in the log.** JUPnP is not installed
yet. Install a UPnP binding (for example `upnpcontrol`) or restart openHAB with such a binding
configured. The bundle stays installed and resolves as soon as JUPnP appears.

**The device registers but the Thing stays offline.** The extension did its job; the binding is not
convinced. Check that the Thing's UDN matches the configured one exactly, and that the binding can
reach the device's control URL.

**The device registers, then disappears after a while.** It stopped answering. Check the log for
`is unavailable` and verify connectivity from the openHAB host:

```sh
curl -sf http://192.0.2.11:1400/xml/device_description.xml >/dev/null && echo reachable
```

**A device was replaced and has a new UDN.** Update the entry. Registration fails closed until the
configured UDN matches.

**High log volume for an unreachable device.** After the first failure the extension logs at `DEBUG`;
only the transition to unavailable is a `WARN`. If you see repeated `WARN`s, the device is
intermittently reachable.

### 13.3 Enabling debug logging

```xml
<Logger level="DEBUG" name="com.metiq.openhab.upnp.registrar"/>
```

Useful checks from the Karaf console:

```text
openhab> bundle:list -t 1000 | grep -i "UPnP registrar"
openhab> scr:list | grep -i registrar
openhab> config:list "(service.pid=com.metiq.openhab.upnp.registrar)"
```

---

## 14. Updating, uninstalling and rolling back

### 14.1 Updating

1. Stop openHAB (or plan a restart).
2. Replace the JAR in `addons/`.
3. Keep the configuration file — the PID does not change between releases of this project.
4. Start openHAB and confirm `Static UPnP registrar started`.

The registry entries are re-created automatically; the Things do not need to be touched.

> The first public release (1.1.0) renamed the package and the configuration PID. Anyone migrating
> from an internal pre-release build must rename the configuration file and recreate its content
> under the new PID.

### 14.2 Uninstalling

1. Delete the JAR from `addons/` and the `.cfg` from `services/`.
2. Restart openHAB.

Registry entries created by the extension expire on their own within `registryTtlSeconds`; entries
created by SSDP are never touched. No Thing, Item, link or rule is removed. Nothing else is changed.

### 14.3 Rolling back

Delete the two files and restart — that is the complete rollback, and it is safe at any time. The
openHAB installation, the bindings and your Things are unaffected either way.

---

## 15. Known limitations

- **Discovery is static.** Only devices you configure are registered. There is no scan, no range
  probe, no automatic import from a subnet.
- **No UI configuration yet.** The `.cfg` file is the only way to configure it; see the roadmap in
  [CHANGELOG.md](../CHANGELOG.md).
- **Time-of-check / time-of-use.** The descriptor is validated before JUPnP retrieves it; a device
  that serves two different descriptors can still redirect openHAB's own retrieval. Fixing that needs
  a JUPnP change.
- **JUPnP's retrieval follows redirects.** Our own fetch refuses them; JUPnP's does not.
- **GENA needs inbound access.** Event delivery requires the device to reach openHAB's HTTP port;
  there is no configuration that avoids that (see [section 10](#10-upnp-event-delivery-gena)).
- **openHAB 5.3 / JUPnP 4 is untested.** The import range allows it, but no verification has been
  done — do not assume it works.
- **One UDN per Thing.** The extension cannot detect that you have configured the same device twice;
  openHAB would then have two Things owning one UDN.
