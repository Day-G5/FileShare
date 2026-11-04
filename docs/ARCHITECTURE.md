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
See `transfer/protocol/Protocol.kt`. QR: `fileshare://v1?s=&p=&sec=&h=ip1,ip2&o=port&t=token&n=name`.
Token required on every request. `Range` resume, SHA-256 verify, `POST /api/ack/{id}` after save.
