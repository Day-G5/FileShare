# Backlog

Not started. These overlap with the Wi-Fi Direct connect path (`transfer/net/WifiDirect.kt`, commit 6b49dfa),
so they build on it instead of on the local-only hotspot (LOHS).

## 1. Share to PC: persistent network name and password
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

## 2. QR options on the PC connect screen
- Add a "Join Wi-Fi" QR (`WIFI:T:WPA;S:<ssid>;P:<pass>;;`, escape `\ ; , : "`) for phones and tablets, next to
  the existing link QR.
- Keep the PIN flow for PCs, since most can't scan.

## 3. Collisions with the phone's own hotspot / tethering
- If the regular hotspot (tethering) is already on, offer to serve on the tethering interface IP
  (`ap*`/`swlan*`/`wlan1`, see `NetworkAddresses.rankHotspotCandidates`) instead of starting another hotspot.
- Prefer modes that coexist with Wi-Fi: Wi-Fi Direct first (already the order for phone-to-phone), LOHS last.
- Remember the user's last connection choice (Wi-Fi / hotspot / tethering) instead of auto-starting a hotspot
  every time.
- LOHS `ERROR_INCOMPATIBLE_MODE` while tethering is on: show a clear message ("Your hotspot is on: share over
  it instead?") and fall back to serving on the tethering interface.
