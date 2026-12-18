#!/usr/bin/env python3
"""Minimal UPnP MediaRenderer fixture for isolated validation.

It is deliberately *not* a Sonos emulator: it exists to prove that a device
registered by the static UPnP registrar is usable by the normal openHAB UPnP
integration (discovery participant, SOAP control and GENA events).

Endpoints:
  GET  /rootDesc.xml        device descriptor
  GET  /scpd/{avt,rcs}.xml  service descriptions
  POST /control/{avt,rcs}   SOAP control
  SUBSCRIBE/UNSUBSCRIBE /event/{avt,rcs}
  GET  /_stats              counters (descriptor fetches, SOAP calls, subscriptions)
  GET  /_notify             send one NOTIFY to every active subscription
"""
import argparse
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

UDN = "FIXTURE-DEVICE-0001"
STATE = {
    "descriptor_fetches": 0,
    "scpd_fetches": 0,
    "soap_calls": 0,
    "subscribe": 0,
    "unsubscribe": 0,
    "notify_sent": 0,
    "transport": "STOPPED",
    "volume": 42,
    "mute": False,
}
SUBSCRIPTIONS = {}
LOCK = threading.Lock()

DEVICE_DESCRIPTOR = f"""<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>Fixture Renderer</friendlyName>
    <manufacturer>Sonos</manufacturer>
    <manufacturerURL>http://example.invalid/</manufacturerURL>
    <modelDescription>Isolated validation fixture</modelDescription>
    <modelName>Fixture</modelName>
    <modelNumber>1</modelNumber>
    <serialNumber>FIXTURE-1</serialNumber>
    <UDN>uuid:{UDN}</UDN>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <SCPDURL>/scpd/avt.xml</SCPDURL>
        <controlURL>/control/avt</controlURL>
        <eventSubURL>/event/avt</eventSubURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <SCPDURL>/scpd/rcs.xml</SCPDURL>
        <controlURL>/control/rcs</controlURL>
        <eventSubURL>/event/rcs</eventSubURL>
      </service>
    </serviceList>
  </device>
</root>
"""


def scpd(service, actions):
    action_xml = []
    for name, args in actions.items():
        arg_xml = "".join(
            f"<argument><name>{a}</name><direction>{d}</direction>"
            f"<relatedStateVariable>{v}</relatedStateVariable></argument>"
            for a, d, v in args
        )
        action_xml.append(
            f"<action><name>{name}</name>"
            f"{'<argumentList>' + arg_xml + '</argumentList>' if arg_xml else ''}</action>"
        )
    variables = {(v) for args in actions.values() for (_, _, v) in args}
    variable_xml = "".join(
        f"<stateVariable sendEvents=\"no\"><name>{v}</name><dataType>string</dataType>"
        f"</stateVariable>"
        for v in sorted(variables)
    )
    return (
        '<?xml version="1.0"?>'
        '<scpd xmlns="urn:schemas-upnp-org:service-1-0">'
        "<specVersion><major>1</major><minor>0</minor></specVersion>"
        f"<actionList>{''.join(action_xml)}</actionList>"
        f"<serviceStateTable>{variable_xml}</serviceStateTable>"
        "</scpd>"
    )


AVT = {
    "SetAVTransportURI": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                          ("CurrentURI", "in", "AVTransportURI"),
                          ("CurrentURIMetaData", "in", "AVTransportURIMetaData")],
    "GetMediaInfo": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                     ("NrTracks", "out", "NumberOfTracks"),
                     ("MediaDuration", "out", "CurrentMediaDuration"),
                     ("CurrentURI", "out", "AVTransportURI"),
                     ("CurrentURIMetaData", "out", "AVTransportURIMetaData")],
    "GetTransportInfo": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                         ("CurrentTransportState", "out", "TransportState"),
                         ("CurrentTransportStatus", "out", "TransportStatus"),
                         ("CurrentSpeed", "out", "TransportPlaySpeed")],
    "GetPositionInfo": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                        ("Track", "out", "CurrentTrack"),
                        ("TrackDuration", "out", "CurrentTrackDuration"),
                        ("TrackMetaData", "out", "CurrentTrackMetaData"),
                        ("TrackURI", "out", "CurrentTrackURI"),
                        ("RelTime", "out", "RelativeTimePosition"),
                        ("AbsTime", "out", "AbsoluteTimePosition")],
    "Play": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"), ("Speed", "in", "TransportPlaySpeed")],
    "Pause": [("InstanceID", "in", "A_ARG_TYPE_InstanceID")],
    "Stop": [("InstanceID", "in", "A_ARG_TYPE_InstanceID")],
    "Seek": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
             ("Unit", "in", "A_ARG_TYPE_SeekMode"),
             ("Target", "in", "A_ARG_TYPE_SeekTarget")],
    "Next": [("InstanceID", "in", "A_ARG_TYPE_InstanceID")],
    "Previous": [("InstanceID", "in", "A_ARG_TYPE_InstanceID")],
    "GetCurrentTransportActions": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                                   ("Actions", "out", "CurrentTransportActions")],
}
RCS = {
    "GetVolume": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                  ("Channel", "in", "A_ARG_TYPE_Channel"),
                  ("DesiredVolume", "out", "Volume")],
    "SetVolume": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                  ("Channel", "in", "A_ARG_TYPE_Channel"),
                  ("DesiredVolume", "in", "Volume")],
    "GetMute": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                ("Channel", "in", "A_ARG_TYPE_Channel"),
                ("CurrentMute", "out", "Mute")],
    "SetMute": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                ("Channel", "in", "A_ARG_TYPE_Channel"),
                ("DesiredMute", "in", "Mute")],
    "ListPresets": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                    ("CurrentPresetNameList", "out", "PresetNameList")],
    "SelectPreset": [("InstanceID", "in", "A_ARG_TYPE_InstanceID"),
                     ("PresetName", "in", "A_ARG_TYPE_PresetName")],
}


def soap_body(service, action):
    values = {
        "CurrentTransportState": STATE["transport"],
        "CurrentTransportStatus": "OK",
        "CurrentSpeed": "1",
        "NrTracks": "1",
        "MediaDuration": "00:03:00",
        "CurrentURI": "http://example.invalid/track.mp3",
        "CurrentURIMetaData": "",
        "Track": "1",
        "TrackDuration": "00:03:00",
        "TrackMetaData": "",
        "TrackURI": "http://example.invalid/track.mp3",
        "RelTime": "00:00:05",
        "AbsTime": "00:00:05",
        "Actions": "Play,Pause,Stop,Seek",
        "DesiredVolume": str(STATE["volume"]),
        "CurrentMute": "1" if STATE["mute"] else "0",
        "CurrentPresetNameList": "FactoryDefaults",
    }
    args = "".join(
        f"<{a}>{values.get(v, '')}</{a}>"
        for (a, direction, v) in AVT.get(action, []) + RCS.get(action, [])
        if direction == "out"
    )
    return (
        '<?xml version="1.0"?>'
        '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
        's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">'
        f"<s:Body><u:{action}Response xmlns:u=\"urn:schemas-upnp-org:service:{service}:1\">"
        f"{args}</u:{action}Response></s:Body></s:Envelope>"
    )


def notify(sid):
    """Send one GENA NOTIFY for the subscription, in its own thread."""
    entry = SUBSCRIPTIONS.get(sid)
    if not entry:
        return
    callbacks, service = entry
    body = (
        '<?xml version="1.0"?>'
        '<e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">'
        "<e:property><LastChange>&lt;Event/&gt;</LastChange></e:property>"
        "</e:propertyset>"
    )
    for callback in callbacks:
        try:
            import urllib.request
            request = urllib.request.Request(callback, data=body.encode(), method="NOTIFY")
            request.add_header("Content-Type", "text/xml; charset=utf-8")
            request.add_header("NT", "upnp:event")
            request.add_header("NTS", "upnp:propchange")
            request.add_header("SID", sid)
            request.add_header("SEQ", "0")
            urllib.request.urlopen(request, timeout=3).read()
            with LOCK:
                STATE["notify_sent"] += 1
        except Exception as error:  # noqa: BLE001 - diagnostics only
            print(f"notify to {callback} failed: {error}", flush=True)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):  # quieter test output
        return

    def _send(self, code, body, content_type="text/xml; charset=utf-8", extra=None):
        payload = body.encode()
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(payload)))
        for key, value in (extra or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self):  # noqa: N802
        if self.path.startswith("/rootDesc.xml"):
            with LOCK:
                STATE["descriptor_fetches"] += 1
            self._send(200, DEVICE_DESCRIPTOR)
        elif self.path.startswith("/scpd/avt"):
            with LOCK:
                STATE["scpd_fetches"] += 1
            self._send(200, scpd("AVTransport", AVT))
        elif self.path.startswith("/scpd/rcs"):
            with LOCK:
                STATE["scpd_fetches"] += 1
            self._send(200, scpd("RenderingControl", RCS))
        elif self.path.startswith("/_stats"):
            import json
            with LOCK:
                self._send(200, json.dumps(STATE), "application/json")
        elif self.path.startswith("/_notify"):
            for sid in list(SUBSCRIPTIONS):
                notify(sid)
            self._send(200, "ok", "text/plain")
        else:
            self._send(404, "not found", "text/plain")

    def do_POST(self):  # noqa: N802
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length).decode(errors="replace")
        if self.path.startswith("/control/"):
            with LOCK:
                STATE["soap_calls"] += 1
            service = "AVTransport" if "/control/avt" in self.path else "RenderingControl"
            action = "GetTransportInfo"
            for candidate in list(AVT) + list(RCS):
                if f"<u:{candidate}" in body:
                    action = candidate
                    break
            if action == "Play":
                STATE["transport"] = "PLAYING"
            elif action == "Pause":
                STATE["transport"] = "PAUSED_PLAYBACK"
            elif action == "Stop":
                STATE["transport"] = "STOPPED"
            self._send(200, soap_body(service, action))
        else:
            self._send(404, "not found", "text/plain")

    def do_SUBSCRIBE(self):  # noqa: N802
        callback = self.headers.get("CALLBACK", "")
        callback = callback.strip("<>").split(">")[0].strip("<>")
        service = "AVTransport" if "/event/avt" in self.path else "RenderingControl"
        sid = f"uuid:{uuid.uuid4()}"
        if self.headers.get("SID"):
            sid = self.headers["SID"]
        SUBSCRIPTIONS[sid] = ([callback] if callback else [], service)
        with LOCK:
            STATE["subscribe"] += 1
        self._send(200, "", "text/plain",
                   {"SID": sid, "TIMEOUT": "Second-1800", "Content-Length": "0"})
        threading.Thread(target=lambda: (time.sleep(1), notify(sid)), daemon=True).start()

    def do_UNSUBSCRIBE(self):  # noqa: N802
        with LOCK:
            STATE["unsubscribe"] += 1
        self._send(200, "", "text/plain", {"Content-Length": "0"})


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=15000)
    args = parser.parse_args()
    server = ThreadingHTTPServer(("0.0.0.0", args.port), Handler)
    print(f"fixture listening on {args.port} udn={UDN}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
