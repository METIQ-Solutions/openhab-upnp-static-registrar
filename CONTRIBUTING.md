# Contributing

Thanks for taking the time to contribute.

## Before you start

- For a bug, open an issue with the openHAB version, the JUPnP version (`bundle:list | grep jupnp`),
  the relevant `openhab.log` lines and your configuration **with addresses redacted**.
- For a security issue, do **not** open a public issue. Follow [SECURITY.md](SECURITY.md).
- For anything larger than a small fix, open an issue first so the approach can be agreed.

## Building and testing

```sh
./mvnw clean verify
```

This compiles the bundle, runs the unit and integration tests, and validates the OSGi manifest and
Declarative Services descriptor. Java 21 or newer and Maven 3.9 or newer are required; the wrapper
downloads Maven for you.

The container-based installation test needs Docker and builds nothing itself:

```sh
./mvnw clean package
./scripts/openhab-integration-test.sh target/openhab-upnp-static-registrar-*.jar
```

It boots a throw-away openHAB, installs the bundle the way the documentation describes, and asserts
that it activates and registers a fixture device.

## Expectations for a change

- Keep the extension additive. It may only consume openHAB's existing `UpnpService`; it must not
  patch openHAB or JUPnP, start a listener, or embed a third-party library. `BundleLayoutTest`
  enforces the embedding rule.
- Keep it generic. Nothing may be specific to one device vendor; vendor details belong in
  configuration and documentation.
- Add a test for a behaviour change. A bug fix should come with a test that fails without it.
- Keep the build reproducible: no timestamps, hostnames or generated values inside the artifact.
- Update `CHANGELOG.md` and the documentation under `docs/`.

## Commit and pull request style

- Conventional commit prefixes (`feat:`, `fix:`, `docs:`, `test:`, `build:`, `chore:`) are
  appreciated but not required.
- Describe **what** changed and **why**, and state what you ran to verify it.
- A pull request should build with `./mvnw clean verify` and keep the public documentation
  consistent with the behaviour.

## License

By contributing you agree that your contribution is licensed under the
[Eclipse Public License 2.0](LICENSE), the license of this project.