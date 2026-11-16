# Backlog

Not started. These overlap with the Wi-Fi Direct connect path (`transfer/net/WifiDirect.kt`, commit 6b49dfa),
so they build on it instead of on the local-only hotspot (LOHS).

## 0. No-QR phone-to-phone connect (priority: the user's pair can't scan QR codes)
Context: the user's phone is an Oppo A12 (ColorOS 6.1.2, Android 9 / API 28). The other phone is weaker and its
camera can't scan QR codes. On API 28 neither `WifiP2pConfig.Builder` nor `WifiNetworkSpecifier` exists.
Since 6b49dfa an Android 9 sender still uses LOHS and an Android 9 receiver uses the legacy `WifiConfiguration` join.

**[x] Phase 1: network list plus code (works on API 26+, no camera, smallest change)**: done. Receive → "Connect without QR"; the sender shows a 6-digit code; `POST /api/login` returns the token. On Android 8/9 the sender's Wi-Fi Direct name and password are random each time.
- Sender on API 26–28: create a Wi-Fi Direct group with legacy `createGroup(channel, listener)`. The framework
  picks the name (`DIRECT-xy-…`), the passphrase and usually 2.4 GHz; read them from `requestGroupInfo`. On API
  29+, keep the 2.4 GHz `WifiP2pConfig.Builder` group with name `DIRECT-FS-<4>` and an 8-digit numeric passphrase.
  LOHS stays the last fallback.
- The sender screen shows, large, beside the QR: the network name, the password, and a 4–6 digit **code**.
  The code is the HTTP PIN and reuses `PinGate`, as PC share does.
- Receiver "Connect without QR": scan Wi-Fi with location on (needed on Android 9; allow for the 4 scans/2 min
  throttle on 9+) and list the `DIRECT-` networks first. The user taps one, then types the password and the code.
  - Join: legacy `WifiConfiguration` on API ≤ 28. On API ≥ 29, use `WifiP2pManager.connect` with
    `WifiP2pConfig.Builder`, falling back to the specifier.
  - Host: `192.168.49.1` for a `DIRECT-` network. For LOHS, use the DHCP gateway (`WifiManager.dhcpInfo.gateway`).
  - Port 8080 is fixed, with fallbacks. Then authenticate with the code (PIN) instead of the token.
- Protocol change: phone clients also accept PIN login; the manifest and file endpoints accept the session cookie.

**Phase 2: "Nearby" list (Xender-style, no typing)**
- Sender: register a Wi-Fi Direct DNS-SD service (`_fileshare._tcp`, with TXT `name`, `v`) and keep peer
  discovery running.
- Receiver: `discoverServices` and show FileShare phones in a Nearby list. On tap, `connect(WifiP2pConfig(deviceAddress))`.
  The sender sees the system invitation dialog and accepts. This is the legacy invite path and works on 8/9.
  After the group forms, HTTP goes to the group owner's address. Who is group owner is negotiated (set the
  sender's `groupOwnerIntent` = 15). If the receiver ends up as group owner, the sender has to connect back,
  so keep the sender as group owner.
- The token arrives over a small TXT record or an unauthenticated `/api/hello` on the P2P link, accepted only
  after the user confirms on the sender.

**ColorOS / low-end notes**
- Run all discovery and group work from the foreground service (`connectedDevice`). ColorOS 6 kills
  background apps.
- Location services must be ON on Android 8–12 for scans and peer discovery. Detect it and prompt up front.
- P2P discovery stops after about 2 minutes on many devices: restart it while the Nearby screen is open.

## 0b. 5 GHz when both phones support it (speed)
- [x] **Show and measure:** the transfer screen shows "Fast 5 GHz link" or "2.4 GHz link" when the band is known
  (a Wi-Fi Direct group on Android 10+, or the receiver's Wi-Fi connection). `FSConnect` logs the average
  `MB/s` and band at the end of each session, timed from the first manifest so connect time is left out.
- [x] **Negotiate the band:** done without waiting for the full Nearby list.
  - While the Receive screen is open, the receiver advertises a Wi-Fi Direct DNS-SD service
    `_fileshare._tcp` with TXT `5g=0/1`.
  - A sender on Android 10+ with 5 GHz runs one service discovery, up to 3 s, ending 0.5 s after the first
    answer. It creates a 5 GHz group only if every receiver that answered has `5g=1`. No answer means 2.4 GHz.
  - The QR code carries `b=5`.
- [x] **Faster (4a66fca → next commit):** the QR now carries the group's exact channel (`f=<MHz>`), so an
  Android 10+ receiver scans one channel instead of a whole band. The 5 GHz try is cut to **3 s**. The band check
  before the group is created now takes at most 1.5 s (0.3 s after the first answer), and the sender polls for
  the fallback signal about every 1 s. Android 8/9 receivers always advertise `5g=0`: their plain Wi-Fi join is
  too slow for a 3 s try, so they get 2.4 GHz straight away.
- [x] **Automatic fallback (was 7 s, now 3 s):** if the receiver's 5 GHz join isn't done in 7 s, it sets TXT `fb=1`.
  The sender, which keeps discovering while it waits, recreates the group on 2.4 GHz with the same name and
  password, so the QR and code already shown stay valid. The receiver then retries on any band for 25 s.
  The 5 GHz group is also dropped for 2.4 GHz if it can't be created at all.
  - Limit: some chips can't run service discovery while they are group owner. Then the switch never comes,
    and the receiver (which said it can do 5 GHz) keeps trying 5 GHz, then joins as plain Wi-Fi.
  - The receiver must open Receive before the sender starts, or the sender picks 2.4 GHz.
- Android 8/9 senders: the system picks the band. The receiver already handles either.

## 1. [x] Share to PC: persistent network name and password
Done: on Android 10+, "Create hotspot" for PC is the Wi-Fi Direct group `DIRECT-FS-FileShare` with a saved 8-digit password, editable on the network choice screen; the URL shows as the address to bookmark. On Android 8/9 the system picks a random name and password, and the UI says so. Still to check on real hardware: Windows joining a `DIRECT-` group.

- LOHS credentials are random and an app can't set them. Wi-Fi Direct credentials can be set.
- Move PC share's hotspot mode to `WifiDirect.createGroup(name, passphrase)`, with a persistent name such as
  `DIRECT-xx-FileShare` (it must start with `DIRECT-` plus 2 alphanumerics) and a saved password.
- Settings: let the user change the password (8–63 chars) and offer a simple default the user can read out.
- Then the PC saves the network and reconnects automatically.
- The group owner IP is stable at `192.168.49.1`. With fixed port 8080, show `http://192.168.49.1:8080` as the
  "bookmark this" address.
- Today `createGroup()` generates the name/password itself. Add optional parameters; phone-to-phone can keep
  random credentials per session.
- Verify on real hardware: Windows 10/11 joining a `DIRECT-` group as a legacy WPA2 client. It should work,
  since the group owner is a normal WPA2-PSK AP, but test it. Also check that the group stays up with no
  P2P peers (only legacy clients) and that it stays on 2.4 GHz.
- Keep LOHS as the fallback when the group can't be created. Credentials are then random again: say so in the UI.

## 2. [x] QR options on the PC connect screen
Done: in hotspot mode, a second "Join Wi-Fi" QR (`QrPayload.wifiJoinQr`) appears under the link QR; the PIN stays for PCs.

- Add a "Join Wi-Fi" QR (`WIFI:T:WPA;S:<ssid>;P:<pass>;;`, escape `\ ; , : "`) for phones and tablets, next to
  the existing link QR.
- Keep the PIN flow for PCs, since most can't scan.

## 3. [x] Collisions with the phone's own hotspot / tethering
Done: if the phone's own hotspot is on (an `ap*`/`swlan*`/`softap*` address), FileShare serves on it instead of starting another, also after a LOHS failure, and shows a note. Wi-Fi Direct is tried before LOHS. The Wi-Fi/hotspot choice is remembered. Not done: an explicit "use my hotspot?" prompt; it switches automatically and says so.

- If the regular hotspot (tethering) is already on, offer to serve on the tethering interface IP
  (`ap*`/`swlan*`/`wlan1`, see `NetworkAddresses.rankHotspotCandidates`) instead of starting another hotspot.
- Prefer modes that coexist with Wi-Fi: Wi-Fi Direct first (already the order for phone-to-phone), LOHS last.
- Remember the user's last connection choice (Wi-Fi / hotspot / tethering) instead of auto-starting a hotspot
  every time.
- LOHS `ERROR_INCOMPATIBLE_MODE` while tethering is on: show a clear message ("Your hotspot is on: share over
  it instead?") and fall back to serving on the tethering interface.
