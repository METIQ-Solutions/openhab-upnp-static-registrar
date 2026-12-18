# Security policy

## Reporting a vulnerability

Do not open a public issue for a security problem.

Use GitHub's private vulnerability reporting on this repository
(**Security** tab, **Report a vulnerability**) and include:

- the affected version (the JAR name or the `Bundle-Version`),
- the openHAB and JUPnP versions,
- a description of the issue and its impact,
- the smallest configuration and steps that reproduce it, with addresses redacted.

You will get an acknowledgement, an assessment, and a coordinated disclosure date.

## Security model in brief

The extension is operated by an administrator, inside an openHAB installation, and it is configured
through an OSGi configuration file that only administrators can write. There is no API, no network
listener and no remote control surface of its own.

What it does with a configured device:

- fetches the descriptor from exactly the configured URL, refusing redirects, with bounded time and
  size and with DTDs and external entities disabled;
- accepts the descriptor only if it declares the configured UDN;
- accepts it only if every `SCPD`, control and event URL in it — including those of embedded
  devices — stays on the configured host;
- hands the device to JUPnP, which then performs its own retrieval and hydration.

What it deliberately does not do: it does not weaken TLS, does not disable host checks, does not
open ports, does not schedule anything for devices it cannot reach, and never removes devices it
did not register.

## Known limitations that are security relevant

- **Time-of-check / time-of-use.** The descriptor is validated before JUPnP retrieves it. A device
  that serves a benign descriptor to the validation and a different one to JUPnP moments later can
  still make openHAB fetch a service description from another host. Closing this would require
  changes inside JUPnP.
- **Redirects during JUPnP's own retrieval.** Redirects are refused on our fetch, not on JUPnP's.
- **UPnP event delivery (GENA).** Discovery and control need no inbound access, but event
  notifications are delivered by the device to openHAB's HTTP port. If you allow that across a
  trust boundary, restrict the rule by source address and keep openHAB's implicit user role
  disabled — otherwise the same rule grants unauthenticated read and control of every Item. See
  [docs/usage.md](docs/usage.md#security-considerations).