# CipherLink — Android Private Communication Client

**CipherLink** is a native Kotlin + Jetpack Compose + Material 3 private communication Android client built to integrate directly with an existing **Go private communication backend** via REST (`/api/v1/`), real-time WebSocket relay (`/ws`), and WebRTC (`audio`/`video` calls + P2P `DataChannel` file transfers).

---

## 1. Opening the Project in Android Studio

1. Open **Android Studio** (Meerkat / Narwhal or newer with AGP 9.1+ and JDK 17/21 support).
2. Select **File → Open** and choose the repository root folder containing `settings.gradle.kts`.
3. Wait for Gradle Sync to complete (no `local.properties` file is checked in; Android Studio will configure SDK paths automatically in the IDE or via `ANDROID_SDK_ROOT`).
4. Target SDK configuration:
   - `minSdk = 26` (Android 8.0 Oreo — required for Adaptive Icons, `java.time.Instant`, and Notification Channels)
   - `targetSdk = 36`
   - `applicationId = com.aistudio.cipherlink.vxqmrt`

---

## 2. Configuring the Backend REST URL

Server endpoints can be configured at runtime from **Screen 2 (`Server Configuration`)** (prefilled on first launch from `BuildConfig` production defaults) and persisted locally via Jetpack DataStore (`ServerConfigDataStore`):

- **Production / Staging (HTTPS required by default)**:
  - Production REST Base URL: `https://chat.asrafmansuri.com.np/api/v1` (normalized to `https://chat.asrafmansuri.com.np/api/v1/`)
- **Local Development / Emulator (Trusted LAN / Dev Mode)**:
  - Toggle **Trusted LAN / Dev Mode (HTTP & WS)** ON in `Server Configuration`.
  - Plaintext HTTP is only permitted when Trusted LAN / Dev Mode is enabled **and** the host is a local/private address (`10.0.2.2`, `localhost`, `127.0.0.1`, `192.168.*.*`, `10.*.*.*`, `172.16-31.*.*`). Public domain plaintext `http://` URLs are always blocked.

---

## 3. Configuring the WebSocket URL

In **Server Configuration**, enter the full WebSocket endpoint matching the Go backend (`GET /ws`, never `/wss/v1` or `/api/v1/ws`):

- **Production**: `wss://chat.asrafmansuri.com.np/ws`
- **Android Emulator + local Go server**: `ws://10.0.2.2:8080/ws` (with Trusted LAN / Dev Mode enabled)
- **Physical Device on LAN**: `ws://<LAN_IP>:8080/ws` (with Trusted LAN / Dev Mode enabled)

WebSocket heartbeat interval (`10s–90s`, default `30s`) can be adjusted anytime in **Settings**.

---

## 4. Testing the Connection

Tapping **Test Connection & Save** launches **Screen 3 (`Server Connection Test`)**, which executes a real 7-step live probe against your candidate server:

1. URL validation & TLS/Trusted-LAN policy verification
2. `GET /api/v1/health`
3. `GET /api/v1/server/info`
4. `GET /api/v1/server/features`
5. `GET /api/v1/server/rtc-config`
6. Live WebSocket upgrade handshake check
7. Latency measurement & persistent server profile activation

Only after all required steps pass can you save and proceed to **Login** or **Registration**. Multiple server profiles are supported and isolated by `serverId`.

---

## 5. Running on the Android Emulator

1. Start your Go backend on your host machine (e.g. listening on `0.0.0.0:8080`).
2. Launch an **Android Emulator (API 26+)**.
3. In CipherLink → **Server Configuration**:
   - **REST API Base URL**: `http://10.0.2.2:8080/api/v1`
   - **WebSocket URL**: `ws://10.0.2.2:8080/ws`
   - Enable **Trusted LAN / Dev Mode**.
4. Tap **Test Connection & Save**, then register or sign in.

*(Note: In the cloud Android Studio streaming preview, localhost `10.0.2.2` only resolves if a backend is running on that container/tunnel; otherwise point the app to an accessible HTTPS/WSS or tunneled endpoint.)*

---

## 6. Running on a Physical Android Device

- **Option A — Public / Reverse-Proxied TLS (Recommended)**:
  - Host your Go backend behind TLS (Caddy/Nginx/Cloudflare/Tailscale Funnel) on `https://` + `wss://`.
  - Enter `https://your-domain.tld/api/v1` and `wss://your-domain.tld/ws` (leave Trusted LAN / Dev Mode OFF).
- **Option B — Local Wi-Fi LAN**:
  - Ensure your computer and phone are on the same Wi-Fi network and firewall allows the Go port (e.g. `8080`).
  - Enter your machine's LAN IP (e.g. `http://192.168.1.50:8080/api/v1` and `ws://192.168.1.50:8080/ws`) with **Trusted LAN / Dev Mode** enabled.
- **USB Port Forwarding Alternative (`adb reverse`)**:
  - Run `adb reverse tcp:8080 tcp:8080` and configure `http://127.0.0.1:8080/api/v1` + `ws://127.0.0.1:8080/ws` with **Trusted LAN / Dev Mode** enabled.

---

## 7. Building a Debug APK

From the repository root:

```bash
./gradlew :app:assembleDebug
```

Output path:
`app/build/outputs/apk/debug/app-debug.apk`

---

## 8. Building a Release APK

Set your upload keystore environment variables (do not commit keystores or passwords):

```bash
export KEYSTORE_PATH=/path/to/my-upload-key.jks
export STORE_PASSWORD=your_store_password
export KEY_PASSWORD=your_key_password

./gradlew :app:assembleRelease
```

Output path:
`app/build/outputs/apk/release/app-release.apk`

---

## 9. Configuring WebRTC & TURN / STUN

- CipherLink fetches ICE server configuration dynamically from **`GET /api/v1/server/rtc-config`** (`ice_servers` array containing `urls`, optional `username`, and `credential`).
- For reliable calls and P2P DataChannel file transfers across symmetric NATs and cellular carriers:
  1. Deploy a **coturn** (TURN/STUN) server accessible over UDP/TCP port `3478` and TLS (`turns:`) port `5349`.
  2. Configure your Go backend's `/api/v1/server/rtc-config` endpoint to return your STUN and time-limited TURN credentials.
  3. On startup and before each call/transfer, CipherLink applies these ICE servers directly to `PeerConnection.RTCConfiguration` (`UnifiedPlan`).

---

## 10. Implemented Features in This Android Client

- **Security & Identity**:
  - Android Keystore AES-256-GCM encrypted token storage (`SecureTokenStore`)
  - Synchronized `TokenRefreshCoordinator` + `SynchronizedTokenAuthenticator` preventing concurrent refresh stampedes
  - Local E2EE engine (`SignalCompatibleCryptoEngine`: X25519 key agreement, Ed25519 identity signatures, HKDF-SHA256 key derivation, AES-256-GCM AEAD message encryption, Safety Number verification)
- **Networking & Sync**:
  - Dynamic multi-server REST client (Retrofit + OkHttp + Moshi) with safe error mapping
  - Single-use ticket-authenticated WebSocket engine (`WebSocketManager`) with `OutgoingEventQueue`, configurable heartbeat watchdog, `ConnectivityManager` network recovery, and jittered exponential backoff
  - Room database (`AppDatabase` v2 with `MIGRATION_1_2`) namespaced by `(serverId, accountId)` + WorkManager `OutboxSyncWorker`
- **Real-Time Communication & P2P Files**:
  - WebRTC 1:1 Voice & Video Calls (`WebRtcEngine`, `CallCoordinator`, `CallForegroundService`) with mute, speaker, camera toggle, camera switch, quality telemetry, and call history
  - Consent-first P2P File Transfers over WebRTC DataChannel (`FileTransferCoordinator`, `TransferForegroundService`) with SHA-256 checksum computation & verification, zero-permission Android Photo Picker (`PickVisualMedia`), and Storage Access Framework document picker
- **UI**:
  - All 20 Material 3 Jetpack Compose screens with adaptive navigation (`NavigationBar` on compact / `NavigationRail` on expanded screens), edge-to-edge `WindowInsets`, Light/Dark/System themes, and local bundled typography (`Space Grotesk`, `Plus Jakarta Sans`, `JetBrains Mono`)
- **Automated Tests (22 tests)**:
  - `RestApiIntegrationTest` (`MockWebServer`), `WebSocketIntegrationTest` (`MockWebServer`), `LocalDatabaseAndCryptoTest` (Room + E2EE + WorkManager), and `CipherLinkUiRobolectricTest` (Compose UI flows)

---

## 11. Features Requiring External Infrastructure

The following components run outside the Android APK and must be hosted separately:

1. **Go Private Communication Backend**: Required for live multi-user authentication, user discovery, contact requests, WebSocket ticket issuance (`POST /api/v1/auth/ws-ticket`), real-time message/signaling relay (`GET /ws?ticket=...`), and transfer metadata registration (`/api/v1/transfers`).
2. **STUN / TURN Server (e.g. coturn)**: Required when peers are behind restrictive mobile/corporate NATs or firewalls that block direct peer-to-peer UDP/ICE hole-punching for calls and WebRTC DataChannel file transfers.
3. **Optional Relay Fallback / Push Notification Gateway (FCM)**: Advertised dynamically via `/api/v1/server/features` (`relay_fallback`, `push_notifications`). CipherLink works fully for foreground and active-service delivery via WebSocket without Google/Firebase dependencies; background wake-ups when the OS terminates idle sockets depend on optional external push infrastructure.
