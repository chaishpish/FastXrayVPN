# FastXray VPN (Native Android · Xray-core)

Complete native Android Kotlin + Jetpack Compose VPN client using real **Xray-core** (`libv2ray.aar`) and **HevSocks5Tunnel** (`hev-socks5-tunnel.aar`) over Android `VpnService`.

## Implemented Features
- **Fixed zero-config feed**: Automatically fetches server configurations on launch from `https://freecode.ct.ws/v2ray`.
- **Persistent caching (DataStore)**: Saves the last valid server list in `ServerCacheStore.kt`, refuses to overwrite valid cache with empty/invalid responses, and shows whether the displayed list is **Fresh** or **Cached**.
- **Hardened multi-protocol parser (`ConfigParser.kt`)**: Parses `vless://`, `vmess://`, `trojan://`, and `ss://` (SIP002, plaintext userinfo, and legacy Base64) with IPv6 support, Reality/TLS/XTLS/WS/gRPC/HTTPUpgrade/xHTTP/HTTP/mKCP/QUIC transports, URL-safe `+` preservation, and full-field deduplication that preserves distinct configs sharing the same host/port.
- **Real Xray latency testing (`LatencyTester.kt`)**: Uses `Libv2ray.measureOutboundDelay()` against `https://www.gstatic.com/generate_204` with concurrency caps and timeouts. TCP handshake timing is used only as an optional preliminary filter and never as final ranking.
- **Verified VPN startup (`XrayVpnService.kt`)**: Verifies `coreController.isRunning`, `Tun2SocksBridge.isRunning()`, AND executes a real HTTPS 204 probe through Xray's local SOCKS5 inbound (`127.0.0.1:10808`) during the `VERIFYING` state before declaring `CONNECTED`.
- **Bounded automatic fallback (`VpnViewModel.kt`)**: Automatically tries up to 3 verified working fallback servers when a selected server fails, stopping cleanly without infinite loops.
- **Native tunnel traffic counters (`Tun2SocksBridge.kt`)**: Reads `TProxyGetStats()` (`[txPackets, txBytes, rxPackets, rxBytes]`) with monotonic clock rate math, falling back to `coreController.queryAllOutboundTrafficStats()` with cumulative accumulation only if native counters are unavailable.
- **Automated CI verification (`.github/workflows/build-apk.yml`)**: Downloads pinned `AndroidLibXrayLite v26.12.22` and `hev-socks5-tunnel 2.21.0` AARs, verifies SHA-256 checksums and ZIP integrity, confirms `arm64-v8a` / `armeabi-v7a` / `x86` / `x86_64` `.so` libraries, checks exact class/method signatures with `javap`, runs `VpnCoreUnitTests.kt` via `gradle testDebugUnitTest`, builds `app-debug.apk`, and confirms native libraries are packaged in the APK.

## Build Instructions
Requires JDK 17, Android SDK 35 (`minSdk = 29`, `targetSdk = 35`), and Gradle. Push this folder as the root of a GitHub repository and run **Build FastXray VPN APK** in the **Actions** tab, or place pinned `libv2ray.aar` (`v26.12.22`) and `hev-socks5-tunnel.aar` (`2.21.0`) inside `app/libs/` and run `gradle testDebugUnitTest assembleDebug` (or open in Android Studio Ladybug+).

## Note on Runtime Verification
Full Gradle compilation, unit test execution, APK packaging, and real-device cross-app VPN traffic testing must be executed on a machine or CI runner with JDK 17, Android SDK 35, and an Android device/emulator.
