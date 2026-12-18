#!/usr/bin/env bash
#
# Fresh-instance installation test.
#
# Boots a throw-away openHAB container and a UPnP device fixture, installs the built
# bundle exactly the way the documentation tells a user to install it (jar in
# `addons/`, configuration in `conf/services/`), and asserts that the bundle activates
# by itself, fetches the fixture's descriptor and registers the device.
#
# The fixture speaks HTTP only -- it answers no SSDP and sends no announcements -- so
# nothing can put it into openHAB's registry except this extension. A passing run is
# therefore evidence of explicit registration, not of native discovery.
#
# openHAB's root logger is WARN, so the extension's INFO lines are invisible by
# default. The test enables that logger (as docs/usage.md tells users to) and restarts
# the container, which doubles as the recovery check: the documented installation ends
# with a restart anyway.
#
# Nothing is exposed on the host: both containers share a private docker network.
#
# Requirements: docker.
# Usage: scripts/openhab-integration-test.sh <bundle.jar> [openhab-image]

set -euo pipefail

BUNDLE=${1:?usage: openhab-integration-test.sh <bundle.jar> [openhab-image]}
IMAGE=${2:-openhab/openhab:5.2.4}
DOCKER=${DOCKER:-docker}
SUDO=${SUDO:-sudo -n}

UDN=FIXTURE-DEVICE-0001
PID=com.metiq.openhab.upnp.registrar
NET=upnp-registrar-it
OH=upnp-registrar-it-openhab
FIX=upnp-registrar-it-fixture
FIXTURE_IMAGE=${FIXTURE_IMAGE:-python:3.12-alpine}
CURL_IMAGE=${CURL_IMAGE:-curlimages/curl:latest}

BOOT_TIMEOUT=${BOOT_TIMEOUT:-600}
JUPNP_TIMEOUT=${JUPNP_TIMEOUT:-240}
ACTIVATE_TIMEOUT=${ACTIVATE_TIMEOUT:-240}
CONSOLE_TIMEOUT=${CONSOLE_TIMEOUT:-45}

SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
REPO_DIR=$(cd "${SCRIPT_DIR}/.." && pwd)
BASE=$(mktemp -d)
FAILURES=0
LOG="${BASE}/userdata/logs/openhab.log"

cleanup() {
  if [ -f "${LOG}" ]; then
    mkdir -p "${REPO_DIR}/target"
    cp "${LOG}" "${REPO_DIR}/target/integration-openhab.log" 2>/dev/null || true
  fi
  ${DOCKER} rm -f "${OH}" "${FIX}" >/dev/null 2>&1 || true
  ${DOCKER} network rm "${NET}" >/dev/null 2>&1 || true
  # Container-written files belong to the openHAB uid; fall back to sudo, never fail the run.
  rm -rf "${BASE}" 2>/dev/null || ${SUDO} rm -rf "${BASE}" 2>/dev/null || true
}
trap cleanup EXIT

step() { printf '\n=== %s\n' "$*"; }
pass() { printf 'PASS %s\n' "$*"; }
fail() { printf 'FAIL %s\n' "$*" >&2; FAILURES=$((FAILURES + 1)); }

check_contains() { # pattern description
  if grep -qa -- "$1" "${LOG}" 2>/dev/null; then pass "$2"; else fail "$2 (pattern not found: $1)"; fi
}

wait_for_log() { # pattern timeout description [from_line]
  local pattern=$1 timeout=$2 description=$3 from=${4:-1} waited=0
  while [ "${waited}" -lt "${timeout}" ]; do
    if tail -n +"${from}" "${LOG}" 2>/dev/null | grep -qa -- "${pattern}"; then
      pass "${description} (after ${waited}s)"
      return 0
    fi
    sleep 5
    waited=$((waited + 5))
  done
  fail "${description} (timed out after ${timeout}s)"
  return 0
}

# openHAB rotates openhab.log when it starts, so line offsets mean nothing across a
# restart. Compare the log's own timestamps instead (the container runs in UTC).
log_since() { # timestamp
  awk -v ts="$1" '
    match($0, /^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9] [0-9][0-9]:[0-9][0-9]:[0-9][0-9]/) {
      if (substr($0, RSTART, 19) >= ts) print
    }' "${LOG}" 2>/dev/null || true
}

wait_for_log_since() { # pattern timeout description since_timestamp
  local pattern=$1 timeout=$2 description=$3 since=$4 waited=0
  while [ "${waited}" -lt "${timeout}" ]; do
    if log_since "${since}" | grep -qa -- "${pattern}"; then
      pass "${description} (after ${waited}s)"
      return 0
    fi
    sleep 5
    waited=$((waited + 5))
  done
  fail "${description} (timed out after ${timeout}s)"
  return 0
}

wait_for_file() { # path timeout description
  local path=$1 timeout=$2 description=$3 waited=0
  while [ "${waited}" -lt "${timeout}" ]; do
    if [ -f "${path}" ]; then
      pass "${description} (after ${waited}s)"
      return 0
    fi
    sleep 5
    waited=$((waited + 5))
  done
  fail "${description} (timed out after ${timeout}s)"
  return 0
}

# The Karaf client can block forever if the console is not ready, so bound every call
# and never let it read the terminal.
console() {
  timeout "${CONSOLE_TIMEOUT}" ${DOCKER} exec "${OH}" \
    /openhab/runtime/bin/client -u openhab -p habopen "$1" < /dev/null 2>&1 || true
}

jupnp_installed() { [ -f "${BASE}/userdata/etc/org.jupnp.cfg" ]; }

ensure_jupnp() { # description
  local description=$1
  wait_for_file "${BASE}/userdata/etc/org.jupnp.cfg" "${JUPNP_TIMEOUT}" "${description}"
  if ! jupnp_installed; then
    step "JUPnP missing: installing the upnpcontrol binding through the console"
    console "feature:install openhab-binding-upnpcontrol" | tail -5
    wait_for_file "${BASE}/userdata/etc/org.jupnp.cfg" "${JUPNP_TIMEOUT}" "${description} (after explicit install)"
  fi
}

stat_counter() { # fixture stats, key -> numeric value of the first matching counter
  echo "$1" | tr ',' '\n' | grep -i "$2" | head -1 | sed 's/[^0-9]//g'
}

fixture_stats() {
  ${DOCKER} run --rm --network "${NET}" "${CURL_IMAGE}" -sf "http://${FIX}:8080/_stats" 2>/dev/null || true
}

diagnostics() { # label
  # scr:list is threshold-free and shows the owning bundle, unlike bundle:list.
  echo "--- $1: components (ours and JUPnP)"
  console "scr:list" | grep -iE "upnp\.registrar|jupnp" || echo "(no matching component)"
  echo "--- $1: addons directory"
  ls -la "${BASE}/addons" 2>/dev/null || true
  echo "--- $1: configured services"
  ls -la "${BASE}/conf/services" 2>/dev/null || true
  echo "--- $1: last log lines"
  tail -25 "${LOG}" 2>/dev/null || true
}

command -v "${DOCKER}" >/dev/null 2>&1 || { echo "docker is required" >&2; exit 2; }
[ -f "${BUNDLE}" ] || { echo "bundle not found: ${BUNDLE}" >&2; exit 2; }

step "preparing a throw-away openHAB home"
mkdir -p "${BASE}/conf/services" "${BASE}/conf/things" "${BASE}/addons" "${BASE}/userdata"
chmod -R 0777 "${BASE}"

cat > "${BASE}/conf/services/addons.cfg" <<'CFG'
package =
binding = upnpcontrol
CFG

cat > "${BASE}/conf/services/${PID}.cfg" <<CFG
devices=${UDN}|http://${FIX}:8080/rootDesc.xml
refreshIntervalSeconds=20
registryTtlSeconds=60
maxBackoffSeconds=60
failureThreshold=2
connectTimeoutMillis=2000
readTimeoutMillis=3000
CFG

cp "${BUNDLE}" "${BASE}/addons/"
echo "bundle: $(basename "${BUNDLE}")"
echo "config PID: ${PID}"

step "starting the device fixture (HTTP only, no SSDP)"
${DOCKER} network create "${NET}" >/dev/null
${DOCKER} run -d --name "${FIX}" --network "${NET}" \
  -v "${REPO_DIR}/test/fixture.py:/fixture.py:ro" \
  "${FIXTURE_IMAGE}" python3 /fixture.py --port 8080 >/dev/null
for _ in $(seq 1 30); do
  if ${DOCKER} logs "${FIX}" 2>&1 | grep -q "fixture listening"; then break; fi
  sleep 1
done
if ${DOCKER} logs "${FIX}" 2>&1 | grep -q "fixture listening"; then
  pass "fixture is serving the descriptor"
else
  fail "fixture did not start"
  ${DOCKER} logs "${FIX}" 2>&1 || true
  exit 1
fi

step "starting openHAB ${IMAGE} with the bundle installed"
${DOCKER} run -d --name "${OH}" --network "${NET}" \
  -v "${BASE}/conf:/openhab/conf" \
  -v "${BASE}/userdata:/openhab/userdata" \
  -v "${BASE}/addons:/openhab/addons" \
  "${IMAGE}" >/dev/null

step "waiting for the first boot (max ${BOOT_TIMEOUT}s)"
wait_for_log "Rule engine started" "${BOOT_TIMEOUT}" "openHAB started"

step "making sure a UPnP transport is available"
ensure_jupnp "JUPnP is available"

step "enabling INFO logging for the registrar (openHAB's root logger is WARN)"
LOG4J2="${BASE}/userdata/etc/log4j2.xml"
if [ ! -f "${LOG4J2}" ]; then
  fail "log4j2.xml not found at ${LOG4J2}"
elif grep -q "${PID}" "${LOG4J2}"; then
  pass "logger already configured"
else
  ${SUDO} sed -i "s#</Loggers>#  <Logger level=\"INFO\" name=\"${PID}\"/>\n    </Loggers>#" "${LOG4J2}" 2>/dev/null \
    || sed -i "s#</Loggers>#  <Logger level=\"INFO\" name=\"${PID}\"/>\n    </Loggers>#" "${LOG4J2}" 2>/dev/null \
    || true
  if grep -q "${PID}" "${LOG4J2}"; then
    pass "logger enabled"
  else
    fail "could not add the logger to log4j2.xml"
  fi
fi

step "restarting the container (documented install step, and the recovery check)"
RESTART_TS=$(date -u '+%Y-%m-%d %H:%M:%S')
${DOCKER} restart "${OH}" >/dev/null
sleep 10
wait_for_log_since "Rule engine started" "${BOOT_TIMEOUT}" "openHAB restarted" "${RESTART_TS}"
wait_for_file "${BASE}/userdata/etc/org.jupnp.cfg" "${JUPNP_TIMEOUT}" "JUPnP is available after the restart"

step "asserting activation and registration after the restart"
# Everything here must be written after RESTART_TS: the first boot activated before
# the logger was raised, so only the post-restart lines are meaningful evidence.
wait_for_log_since "Static UPnP registrar started with 1 device(s)" "${ACTIVATE_TIMEOUT}" \
  "registrar activated without any manual step" "${RESTART_TS}"
wait_for_log_since "Registering static UPnP device ${UDN}" "${ACTIVATE_TIMEOUT}" \
  "device registered from the configured descriptor URL" "${RESTART_TS}"
wait_for_log_since "Static UPnP device ${UDN} is available at" "${ACTIVATE_TIMEOUT}" \
  "device reported available" "${RESTART_TS}"

if grep -qa "Could not resolve module: ${PID}" "${LOG}"; then
  fail "the bundle did not resolve"
else
  pass "bundle resolved"
fi

step "asserting the fixture really served our registration"
STATS=$(fixture_stats)
echo "${STATS}"
FETCHES=$(stat_counter "${STATS}" descriptor)
if [ -n "${FETCHES}" ] && [ "${FETCHES}" -ge 1 ]; then
  pass "descriptor fetched ${FETCHES}x from the fixture (no SSDP could have done it)"
else
  fail "the fixture was never contacted"
fi

step "waiting one renewal window (refreshIntervalSeconds=20, registryTtlSeconds=60)"
sleep 65
STATS2=$(fixture_stats)
echo "${STATS2}"
FETCHES2=$(stat_counter "${STATS2}" descriptor)
if [ -n "${FETCHES2}" ] && [ -n "${FETCHES}" ] && [ "${FETCHES2}" -gt "${FETCHES}" ]; then
  pass "descriptor was re-fetched for renewal (${FETCHES} -> ${FETCHES2})"
else
  fail "no renewal fetch observed (${FETCHES} -> ${FETCHES2})"
fi
if grep -qa "Static UPnP registrar stopped" "${LOG}"; then
  fail "the registrar stopped during the run"
else
  pass "registrar stayed active across the TTL window"
fi
if grep -qa "is unavailable" "${LOG}"; then
  fail "a device was reported unavailable during the run"
else
  pass "no device failures during the run"
fi

step "collecting evidence"
echo "--- registrar log lines"
grep -a -i "upnp.registrar\|Static UPnP" "${LOG}" | tail -20 || true
echo "--- container status"
${DOCKER} ps --filter "name=${OH}" --format '{{.Names}} {{.Status}}'

if [ "${FAILURES}" -ne 0 ]; then
  step "diagnostics"
  diagnostics "end of run"
fi

printf '\n'
if [ "${FAILURES}" -eq 0 ]; then
  echo "RESULT: PASS"
  exit 0
fi
echo "RESULT: FAIL (${FAILURES} failing checks)"
exit 1
