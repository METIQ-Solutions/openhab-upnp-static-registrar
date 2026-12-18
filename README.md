# openHAB static UPnP registrar

[![CI](https://github.com/METIQ-Solutions/openhab-upnp-static-registrar/actions/workflows/ci.yml/badge.svg)](https://github.com/METIQ-Solutions/openhab-upnp-static-registrar/actions/workflows/ci.yml)
[![License: EPL-2.0](https://img.shields.io/badge/license-EPL--2.0-blue.svg)](LICENSE)

An additive openHAB extension that registers operator-configured UPnP devices in the JUPnP
registry that openHAB already runs.

**The problem it solves:** UPnP discovery relies on SSDP, which is multicast and does not cross a
router. When a device lives on a different VLAN or subnet than openHAB — a segmented IoT network,
a guest network, a separate switch — openHAB never learns it exists, even though its HTTP endpoints
are perfectly reachable. The usual workarounds are to flatten the network, to add an SSDP relay, or
to patch a binding. This extension does none of that: you tell it where the devices are, and it
places them into the registry openHAB already uses, so existing Things, bindings and rules keep
working unchanged.

It does not modify openHAB or JUPnP, does not start a network listener, and is removed by deleting
one JAR.

## Supported versions

| openHAB | JUPnP | Status |
|---|---|---|
| 5.2.x (tested with 5.2.4) | 3.0.4 | **Verified** — unit, integration and fresh-container installation tests, plus production acceptance |
| 5.3.x | 4.0.0.Mx | **Expected, not verified** — the bundle imports JUPnP with the range `[3.0,5)`, but it has not been tested against 5.3 |

Anything older is out of scope. Do not treat "expected" as tested; see
[docs/implementation.md](docs/implementation.md#compatibility).

## Quick start

1. Download the JAR from [Releases](../../releases) and put it in `$OPENHAB_USERDATA/../addons/`.
2. Create `$OPENHAB_USERDATA/etc/com.metiq.openhab.upnp.registrar.cfg`:

   ```ini
   devices=YOUR-DEVICE-UDN|http://192.0.2.10:1400/xml/device_description.xml
   ```

3. Restart openHAB and check `openhab.log` for `Static UPnP registrar started`.

Full instructions, Docker and Windows layouts, firewall rules, security notes and troubleshooting
are in **[docs/usage.md](docs/usage.md)**. How it works internally is in
**[docs/implementation.md](docs/implementation.md)**.

## Documentation

| Document | Contents |
|---|---|
| [docs/usage.md](docs/usage.md) | Installation, configuration reference, device discovery, firewall, GENA, security, troubleshooting, upgrade and removal |
| [docs/implementation.md](docs/implementation.md) | Architecture, DS lifecycle, validation, renewal, retry, threading, JUPnP API contract, build, tests and release process |
| [CHANGELOG.md](CHANGELOG.md) | Release history |
| [SECURITY.md](SECURITY.md) | How to report a vulnerability, and the security model |

## Examples

- [`examples/sonos.cfg.example`](examples/sonos.cfg.example) — several Sonos players on a segmented network
- [`examples/generic.cfg.example`](examples/generic.cfg.example) — any UPnP device

## Building

```sh
./mvnw clean verify    # compiles, runs all tests, produces target/*.jar

# Container-based installation test: boots a fresh openHAB, installs the bundle the
# documented way, and asserts activation, registration and restart recovery.
./mvnw clean package
./scripts/openhab-integration-test.sh target/openhab-upnp-static-registrar-*.jar   # needs Docker
```

## License

[Eclipse Public License 2.0](LICENSE). The bundle imports JUPnP (CDDL-1.0) at runtime and does not
redistribute it; see [NOTICE](NOTICE).
