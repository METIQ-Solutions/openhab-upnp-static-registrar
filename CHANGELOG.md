# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Planned

- Configuration through the standard openHAB UI (Configuration Admin metatype, no `.cfg` file).
- Register a device by IP address or descriptor URL and confirm the UDN that is discovered.
- openHAB Community Marketplace distribution.
- Verified openHAB 5.3 / JUPnP 4 compatibility.

## [1.1.0] - 2026-12-18

First public release. This is the same functionality that was validated in a production
installation, republished under the public `com.metiq.openhab.upnp.registrar` namespace.

### Added

- OSGi bundle that registers operator-configured UPnP devices in openHAB's existing JUPnP
  registry, for devices that SSDP cannot reach across a routed network boundary.
- Configuration PID `com.metiq.openhab.upnp.registrar` with a `<udn>|<descriptor-url>` device list
  and tuning for refresh interval, registry TTL, failure threshold, backoff and timeouts.
- Descriptor pre-validation: UDN comparison, `URLBase` and service URL host restriction, DTD and
  external entity refusal, bounded response size, refused redirects.
- Registry expiry refresh that leaves services and GENA subscriptions untouched, and a failure
  backoff that lets unreachable devices expire instead of being kept alive forever.
- Automatic recovery across JUPnP restarts and openHAB restarts.
- Regression test that fails the build when the Declarative Services descriptor or the
  `Service-Component` manifest header is missing.
- Container-based installation test that installs the bundle the documented way into a fresh
  openHAB, asserts activation and registration against a UPnP fixture, and asserts recovery after
  a container restart.

### Changed from the internal 1.0.0 build

- Java packages, OSGi symbolic name and configuration PID moved from the internal pre-release namespace
  to `com.metiq.openhab.upnp.registrar`. **The configuration file must be renamed and the PID inside
  it re-created; an existing installation cannot be upgraded in place without that change.**
- Mockito raised to 5.18.0 so the test suite also runs on JDK 25.
- Explicit `org.jupnp.model` import range added, so the bundle stays compatible with JUPnP 4.

[Unreleased]: https://github.com/METIQ-Solutions/openhab-upnp-static-registrar/compare/v1.1.0...HEAD
[1.1.0]: https://github.com/METIQ-Solutions/openhab-upnp-static-registrar/releases/tag/v1.1.0