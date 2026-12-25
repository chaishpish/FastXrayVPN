Pinned native archives required for local Android Studio / Gradle builds:

1. libv2ray.aar — 2dust/AndroidLibXrayLite v26.12.22 (stable)
   URL:    https://github.com/2dust/AndroidLibXrayLite/releases/download/v26.12.22/libv2ray.aar
   SHA256: 6dd2e2a0d7a07713790b96109020667594db920153c5a0e924a7dbfa166330e0

2. hev-socks5-tunnel.aar — heiher/hev-socks5-tunnel 2.21.0 (stable)
   URL:    https://github.com/heiher/hev-socks5-tunnel/releases/download/2.21.0/hev-socks5-tunnel.aar
   SHA256: 1bbdf035cf1185bcff63a3c8396b4949cff8cf385023d3f4d16dff786902ad34

Note: hev-socks5-tunnel 2.21.0 declares minSdkVersion="29" (Android 10+).
The included GitHub Actions workflow (.github/workflows/build-apk.yml) downloads, verifies SHA-256 checksums, inspects ABIs and javap signatures, runs unit tests, and builds app-debug.apk automatically.
