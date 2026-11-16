# Architecture

```
ui/ (Compose screens, ViewModels)            data/ (Room history)      ads/, billing/
        │  calls + observes                         ▲ HistorySink
        ▼                                            │
transfer/session/TransferSessionManager  ── owns ──► transfer/server/TransferServer (NanoHTTPD)
        │                                            transfer/client/TransferClient (HttpURLConnection)
        │                                            transfer/net/HotspotController, WifiJoiner
        └─ starts ► transfer/service/TransferService (foreground, connectedDevice)
```

## Transfer core contract (UI must use only this)

`FileShareApp.container.sessionManager: TransferSessionManager`

| Call | Effect |
|---|---|
| `startSend(sources: List<ShareSource>)` | hash files → local-only hotspot (falls back to current Wi-Fi) → server → `state.qrContent` |
| `startPcShare(sources)` | same server + browser page + uploads; prefers current Wi-Fi. Show `state.pcUrl` (and QR of it) |
| `startReceive(qrText): Boolean` | false if not a FileShare QR. Joins Wi-Fi, downloads, verifies, saves to Downloads/FileShare |
| `stop()` | ends session (PC share → COMPLETED if anything moved, else CANCELLED) |
| `reset()` | after a terminal phase, back to IDLE |
| `state: StateFlow<SessionState>` | everything the UI renders |

`SessionState.phase`: IDLE → PREPARING → WAITING_FOR_PEER (sender) / CONNECTING (receiver) → TRANSFERRING → COMPLETED | FAILED | CANCELLED.
Show the interstitial only on the transition into COMPLETED, never while `phase.isActive`.

Building sources: `ShareSources.fromUri(context, uri)` (photo picker / SAF / MediaStore) and
`ShareSources.fromApk(path, displayName, group)` (installed apps: `applicationInfo.sourceDir` plus `splitSourceDirs`).

History: `AppContainer.historySink` receives a `HistoryRecord` for each finished file.

## Protocol
See `transfer/protocol/Protocol.kt`. QR: `fileshare://v1?s=&p=&sec=&h=ip1,ip2&o=port&t=token&n=name[&m=p2p]`.

Phone-to-phone hotspot mode (`transfer/net/WifiDirect`): on Android 10+ the sender first creates a
Wi-Fi Direct group `DIRECT-FS-xxxx` forced to 2.4 GHz (WPA2) and sets `m=p2p`; Android 10+ receivers
join with `WifiP2pManager.connect` (no approval dialog), falling back to `WifiNetworkSpecifier`,
and 8/9 receivers use the legacy join (the group is a normal WPA2 AP). If the group can't be
created, the sender falls back to the local-only hotspot. Android 8/9 senders also host a group
(legacy `createGroup`, with a system-chosen random name/password).
PC share in hotspot mode uses the group `DIRECT-FS-FileShare` with a saved password (`NetworkPrefs`, Android 10+),
so the URL stays `http://192.168.49.1:8080`. If the phone's own hotspot is on, FileShare serves on it instead.

No-QR receive: the sender shows a 6-digit code (`PinGate`). The receiver joins the network it picked or typed,
then `POST /api/login {"pin"}` returns the session token (`TransferClient.loginWithCode`), trying
192.168.49.1 / the DHCP gateway on ports 8080–8083.
Connect timing: `adb logcat -s FSConnect` (`transfer/net/ConnectLog`).
Token required on every request. `Range` resume, SHA-256 verify, `POST /api/ack/{id}` after save,
`POST /api/done` when the receiver has finished (sender then completes even if some files failed).
The sender snapshots each file's size when hashing; if the file changes afterwards it answers 409.
The receiver names part files by index, never by the peer's id.

## Permissions per Android version
- 8–12: ACCESS_FINE_LOCATION + Location services on (hotspot; legacy join on 8/9). 8/9 also WRITE_EXTERNAL_STORAGE.
- 13+: NEARBY_WIFI_DEVICES (neverForLocation), POST_NOTIFICATIONS (optional).
- 17+ (targetSdk 37): ACCESS_LOCAL_NETWORK (runtime) for the LAN server/client.
