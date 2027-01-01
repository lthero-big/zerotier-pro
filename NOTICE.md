# Third-Party Licenses and Upstream Attribution

This project (**ZeroTier Portal Edition**) is a derivative open-source work adapted specifically for PlayStation Portal (Android 13 / API 33, `arm64-v8a`).

## Upstream Projects & Licenses

1. **vnimy/ZeroTier-Android**
   - Upstream repository: https://github.com/vnimy/ZeroTier-Android
   - License: GNU General Public License v2.0 (see [LICENSE](LICENSE))
   - Role: Android client base, Planet URL sync architecture, ZeroTierOne 1.16.2 JNI CMake patch (`tools/core-patches/0001-jni-1.16.2.patch`).

2. **kaaass/ZerotierFix**
   - Upstream repository: https://github.com/kaaass/ZerotierFix
   - License: GNU General Public License v2.0 (see [LICENSE](LICENSE))
   - Role: Original third-party Android ZeroTier client with custom Planet/Moon support, TUN/TAP adapter, ARP/NDP tables, and GreenDAO schema.

3. **zerotier/ZeroTierOne**
   - Upstream repository: https://github.com/zerotier/ZeroTierOne
   - Submodule path: `externals/core` (v1.16.2)
   - Pinned commit: `fc5c3ec22090b5b2a0f274e863651fe9ca489bf4`, plus the build-only change in `tools/core-patches/0001-jni-1.16.2.patch`.
   - License: Mozilla Public License 2.0 (MPL-2.0) for everything except `ext/` and `nonfree/` (see `externals/core/LICENSE.txt` and `externals/core/LICENSE-MPL.txt`). Some `java/` files still carry an older GPLv3-or-later header; upstream's `LICENSE.txt` places them under MPL-2.0.
   - Code under `ext/` used by the build (http-parser, prometheus-cpp-lite) keeps its own license. No file under `nonfree/` is compiled into this app.
   - Role: ZeroTier core virtual networking protocol and JNI SDK (`libZeroTierOneJNI.so`).

## Major Modifications for PS Portal Edition (2027-01-01)

- Replaced AppCompat OverflowMenu, `PopupWindow`, `PopupMenu`, and `AlertDialog` with dedicated standard Activities and in-window overlays to eliminate Sony Android 13 `PopupWindow.update` (`WindowManager.LayoutParams.gravity`) `NullPointerException` crashes and `AlertDialog` incompatibilities.
- Removed dependencies on Android `DocumentsUI` (`ACTION_OPEN_DOCUMENT` / `ACTION_GET_CONTENT`), camera / QR scanning (`zxing-android-embedded`), and unused Material/Navigation libraries.
- Built a dedicated 1920×1080 landscape UI with DualSense D-pad focus highlights and forced ASCII IME input mode for URL / Network ID fields.
- Added strict ZeroTier `World.hpp` binary structure validation for custom Planet downloads, preserving existing valid configurations and node identity on error.
- Hardened `ZeroTierOneService` with asynchronous startup (eliminating main-thread network I/O), TUN configuration fingerprinting (preventing redundant TUN teardown/rebuilds), `setUnderlyingNetworks` updates, UDP socket recovery on Wi-Fi switch and screen-on wakeup, and truthful authorization/connection status reporting.
- Added a desensitized runtime diagnostics and log export screen (`DiagnosticsActivity` / `DiagnosticLogger`) that strips tokens, Authorization headers, query secrets, and ZeroTier private identities.

## Trademark Disclaimer

ZeroTier is a trademark of ZeroTier, Inc. PlayStation and PlayStation Portal are trademarks of Sony Interactive Entertainment Inc. This is an independent, unofficial open-source project not affiliated with or endorsed by ZeroTier, Inc. or Sony Interactive Entertainment Inc.
