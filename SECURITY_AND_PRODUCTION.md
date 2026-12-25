# Security, Leak Protection & On-Device Acceptance Testing

## Pinned & Inspected Native Library Versions
- **`2dust/AndroidLibXrayLite` `v26.12.22`** (stable)
  - SHA-256: `6dd2e2a0d7a07713790b96109020667594db920153c5a0e924a7dbfa166330e0`
  - `minSdkVersion`: `24`
  - ABIs: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` (`libgojni.so`)
  - Assets bundled: `geoip.dat`, `geoip-only-cn-private.dat`, `geosite.dat`
  - Verified APIs (from `libv2ray-sources.jar`, SHA-256 `2176e9d8745af6b44d353e20c442dce66becf258b9941ebbaada87f72dfed0f0`):
    - `Libv2ray.initCoreEnv(String, String): void`
    - `Libv2ray.newCoreController(CoreCallbackHandler): CoreController`
    - `Libv2ray.measureOutboundDelay(String, String): long throws Exception`
    - `CoreController.startLoop(String, int): void throws Exception`
    - `CoreController.stopLoop(): void throws Exception`
    - `CoreController.getIsRunning(): boolean`
    - `CoreController.measureDelay(String): long throws Exception`
    - `CoreController.queryAllOutboundTrafficStats(): String` (retrieves and resets counters: `tag,direction,value;`)
- **`heiher/hev-socks5-tunnel` `2.21.0`** (stable)
  - SHA-256: `1bbdf035cf1185bcff63a3c8396b4949cff8cf385023d3f4d16dff786902ad34`
  - `minSdkVersion`: **`29`** (Android 10+; app `minSdk` is pinned to `29` to match)
  - ABIs: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` (`libhev-socks5-tunnel.so`)
  - Verified class: `hev.htproxy.TProxyService` (`TProxyStartService(String, int): boolean`, `TProxyStopService`, `TProxyIsRunning`, `TProxyGetStats(): long[]` -> `[txPackets, txBytes, rxPackets, rxBytes]`)

## Kill Switch, Always-on VPN & Leak Protection
An application-level VPN service **cannot guarantee zero traffic leaks** on Android if the OS kills the `:vpn` process, crashes, or during rapid handoffs. For guaranteed OS-level leak prevention:
1. Open **Android Settings → Network & internet → VPN → FastXray VPN (gear icon)**.
2. Enable **Always-on VPN**.
3. Enable **Block connections without VPN** (Android Lockdown mode).

DNS & IPv6 routing protections built into the app:
- Routes both IPv4 (`0.0.0.0/0`) and IPv6 (`::/0`) into the TUN interface.
- Configures IPv4 (`1.1.1.1`, `8.8.8.8`) and IPv6 (`2606:4700:4700::1111`) DNS servers.
- Xray routes inbound `port: 53` DNS traffic to the `dns-out` outbound resolved via DoH (`https://1.1.1.1/dns-query`, `https://dns.google/dns-query`).
- Registers a `ConnectivityManager.NetworkCallback` to call `setUnderlyingNetworks()` on Wi-Fi ↔ cellular switches.
- Calls `addDisallowedApplication(packageName)` strictly on this app's own UID to prevent routing loops.

## Mandatory On-Device Acceptance Test Checklist
A successful SOCKS5 probe inside the app alone is **not** proof that system-wide TUN routing works. Before declaring production readiness, execute on a physical Android 10+ device:
1. Install `app-debug.apk`, launch, confirm servers load from `https://freecode.ct.ws/sarvserver.txt` (and persist across airplane-mode restart as **Cached**).
2. Confirm proxy latency rankings use `Libv2ray.measureOutboundDelay()` and connect to the fastest working server.
3. Open a **separate browser app** (e.g., Chrome) and check:
   - Public IPv4/IPv6 matches the selected proxy exit node (not the ISP IP).
   - DNS leak test shows Cloudflare/Google resolvers (not the ISP resolver).
   - `txPackets` and `rxPackets` counters increase live inside FastXray VPN while browsing in Chrome.
4. Switch Wi-Fi off → cellular on and verify browsing recovers without reconnect loops.
5. Revoke VPN permission in Android Settings and confirm clean teardown (`DISCONNECTED`, notification dismissed).
6. Test fallback: select an unreachable server, confirm automatic failover to the next working node (max 3 attempts), and verify no false `CONNECTED` status when all servers fail.
7. Disconnect, verify traffic returns cleanly to direct network, then reconnect.
