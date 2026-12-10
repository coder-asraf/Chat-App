# CipherLink Backend API Compatibility Specification

This document specifies the exact REST and WebSocket protocol implemented by the **CipherLink Android** client to interoperate with the Go private communication backend.

---

## 1. Transport, Base URL, & Authentication Model

- **REST Base URL**: Configurable per server profile via `ServerConfigScreen`, normalized to end with `/api/v1/` (confirmed production default: `https://chat.asrafmansuri.com.np/api/v1/`).
- **WebSocket URL**: Configurable per server profile at `/ws` (confirmed production default: `wss://chat.asrafmansuri.com.np/ws`; never `/wss/v1` or `/api/v1/ws`).
- **TLS Policy**: HTTPS/WSS is enforced by default. Plaintext HTTP/WS is rejected unless **Trusted LAN / Dev Mode** (`allowInsecure = true`) is explicitly enabled for local/private hosts (`10.0.2.2`, `localhost`, `127.0.0.1`, `192.168.x.x`, `10.x.x.x`, `172.16–31.x.x`).
- **REST Authentication**: `Authorization: Bearer <access_token>` header attached automatically to all protected endpoints. Token refresh (`POST /auth/refresh`) uses a synchronized `Mutex` in `TokenRefreshCoordinator` and OkHttp `Authenticator` (`SynchronizedTokenAuthenticator`) for transparent refresh token rotation on HTTP `401`.
- **WebSocket Authentication**: Single-use WebSocket ticket obtained via `POST /api/v1/auth/ws-ticket` (short-lived, e.g. 30s), attached as `/ws?ticket=<ticket>` during the OkHttp WebSocket HTTP 101 upgrade handshake. The client transitions to `AUTHENTICATING` on open and only transitions to `AUTHENTICATED` (`ONLINE`) upon receiving `"auth.success"`.

---

## 2. Standard REST Error Envelope

All non-2xx responses are parsed by `SafeApiCaller` using:

```json
{
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "Human-readable error description"
  }
}
```

### HTTP Status & Terminal Error Code Mapping

| HTTP Status | Client Error Mapping | Behavior |
|---|---|---|
| `400` | `AppError.BadRequest` | Surfaces `error.message` to user |
| `401` | `AppError.Unauthorized` | Triggers `TokenRefreshCoordinator` on eligible GET/DELETE/ws-ticket calls; logs out on `401`/`403` during `/auth/refresh` |
| `403` | `AppError.Forbidden` | Terminal session revocation if `code` is `DEVICE_REVOKED`, `ACCOUNT_SUSPENDED`, `SESSION_REVOKED`, or `INVALID_REFRESH_TOKEN` |
| `404` | `AppError.NotFound` | Surfaces `error.message` |
| `409` | `AppError.Conflict` | Surfaces `error.message` (e.g. duplicate contact request) |
| `422` | `AppError.Validation` | Surfaces validation message |
| `429` | `AppError.RateLimited` | Surfaces rate-limit warning |
| `500–599` | `AppError.ServerFailure` | Surfaces safe server error without raw trace |

---

## 3. REST API Endpoints (`/api/v1/...`)

### 3.1 Server Discovery & Configuration (Public)

#### `GET /api/v1/health`
- **Auth**: None
- **Response (`200`)**:
```json
{
  "database": { "connected": true, "migrations": 1 },
  "status": "healthy",
  "timestamp": "2026-12-10T10:00:00Z",
  "websocket": { "active_connections": 1, "status": "ready" }
}
```

#### `GET /api/v1/server/info`
- **Auth**: None
- **Response (`200`)**:
```json
{
  "server_name": "AegisRelay Private Node",
  "registration_enabled": true,
  "maintenance_mode": false,
  "setup_required": false,
  "api_version": "v1"
}
```

#### `GET /api/v1/server/features`
- **Auth**: None
- **Response (`200`)**:
```json
{
  "max_transfer_size": 104857600,
  "registration_enabled": true,
  "webrtc_file_transfer": true,
  "websocket_gateway": true
}
```

#### `GET /api/v1/server/rtc-config`
- **Auth**: None
- **Response (`200`)**:
```json
{
  "ice_servers": [
    { "urls": ["stun:stun.l.google.com:19302"] }
  ],
  "note": "WebRTC DataChannel P2P transfers do not store file bytes on the server. TURN relays are used only when direct P2P traversal fails."
}
```

---

### 3.2 Authentication & Sessions

#### `POST /api/v1/auth/register`
- **Auth**: None (feature-gated by `server/features.registration`)
- **Request**:
```json
{
  "username": "alice",
  "password": "strongpassword",
  "display_name": "Alice",
  "device": {
    "device_name": "Pixel 9",
    "platform": "android",
    "app_version": "1.0.0"
  }
}
```
- **Response (`200`/`201`)**: `AuthResponse`

#### `POST /api/v1/auth/login`
- **Auth**: None
- **Request**:
```json
{
  "username": "alice",
  "password": "strongpassword",
  "device": {
    "device_name": "Pixel 9",
    "platform": "android",
    "app_version": "1.0.0"
  }
}
```
- **Response (`200`) (`AuthResponse`)**:
```json
{
  "access_token": "jwt...",
  "refresh_token": "rt...",
  "token_type": "Bearer",
  "expires_in": 900,
  "device_id": "dev-123",
  "user": {
    "id": "u-1",
    "username": "alice",
    "display_name": "Alice",
    "status": "active",
    "public_identity_key": "..."
  }
}
```

#### `POST /api/v1/auth/refresh`
- **Auth**: None (uses refresh token rotation)
- **Request**: `{ "refresh_token": "rt..." }`
- **Response (`200`)**: `AuthResponse` with new rotated `access_token` and `refresh_token`.

#### `POST /api/v1/auth/logout`
- **Auth**: Bearer
- **Response (`200`)**: `{ "status": "ok", "message": "Logged out" }`

#### `POST /api/v1/auth/logout-all`
- **Auth**: Bearer
- **Response (`200`)**: `{ "status": "ok" }`

#### `POST /api/v1/auth/change-password`
- **Auth**: Bearer
- **Request**: `{ "current_password": "...", "new_password": "..." }`
- **Response (`200`)**: `{ "status": "ok" }`

#### `POST /api/v1/auth/ws-ticket`
- **Auth**: Bearer
- **Response (`200`)**:
```json
{
  "ticket": "single-use-opaque-ticket",
  "expires_in": 30
}
```

#### `GET /api/v1/auth/sessions`
- **Auth**: Bearer
- **Response (`200`)**:
```json
{
  "sessions": [
    {
      "id": "sess-1",
      "device_id": "dev-1",
      "device_name": "Pixel 9",
      "platform": "android",
      "ip_address": "203.0.113.10",
      "created_at": "2026-12-10T08:00:00Z",
      "last_active_at": "2026-12-10T10:00:00Z",
      "current": true
    }
  ]
}
```

#### `DELETE /api/v1/auth/sessions/{sessionId}`
- **Auth**: Bearer
- **Response (`200`)**: `{ "status": "ok" }`

---

### 3.3 Users

#### `GET /api/v1/users/me`
- **Auth**: Bearer
- **Response (`200`)**: `UserDto`

#### `PATCH /api/v1/users/me`
- **Auth**: Bearer
- **Request**: `{ "display_name": "Alice Cooper", "status": "active" }`
- **Response (`200`)**: `UserDto`

#### `GET /api/v1/users?search={query}&page={1}&limit={20}`
- **Auth**: Bearer
- **Response (`200`)**: `{ "users": [ UserDto ], "page": 1, "limit": 20, "total": 1 }`

#### `GET /api/v1/users/{userId}`
- **Auth**: Bearer
- **Response (`200`)**: `UserDto`

---

### 3.4 Devices & E2EE Keys

#### `POST /api/v1/devices/register`
- **Auth**: Bearer
- **Request**:
```json
{
  "device_id": "dev-123",
  "device_name": "Pixel 9",
  "platform": "android",
  "app_version": "1.0.0",
  "public_identity_key": "{\"x25519\":\"...\",\"ed25519\":\"...\"}",
  "signed_prekey": "...",
  "signed_prekey_signature": "...",
  "one_time_prekeys": ["...", "..."]
}
```
- **Response (`200`/`201`)**: `DeviceDto`

#### `GET /api/v1/devices`
- **Auth**: Bearer
- **Response (`200`)**: `{ "devices": [ DeviceDto ] }`

#### `GET /api/v1/devices/{deviceId}`
- **Auth**: Bearer
- **Response (`200`)**: `DeviceDto`

#### `DELETE /api/v1/devices/{deviceId}`
- **Auth**: Bearer
- **Response (`200`)**: `{ "status": "ok" }`

---

### 3.5 Contacts & Moderation

#### `GET /api/v1/contacts`
- **Auth**: Bearer
- **Response (`200`)**: `{ "contacts": [ ContactDto ] }`

#### `POST /api/v1/contacts/requests`
- **Auth**: Bearer
- **Request**: `{ "recipient_id": "u-2", "username": "bob" }` (either field accepted)
- **Response (`200`/`201`)**: `ContactRequestDto`

#### `GET /api/v1/contacts/requests`
- **Auth**: Bearer
- **Response (`200`)**: `{ "requests": [ ContactRequestDto ] }` (`direction`: `"incoming"` or `"outgoing"`)

#### `POST /api/v1/contacts/requests/{requestId}/accept`
- **Auth**: Bearer
- **Response (`200`)**: `{ "status": "accepted" }`

#### `POST /api/v1/contacts/requests/{requestId}/reject`
- **Auth**: Bearer
- **Response (`200`)**: `{ "status": "rejected" }`

#### `DELETE /api/v1/contacts/{userId}`
- **Auth**: Bearer
- **Response (`200`)**: `{ "status": "ok" }`

#### `POST /api/v1/contacts/{userId}/block`
- **Auth**: Bearer
- **Response (`200`)**: `{ "status": "ok" }`

#### `DELETE /api/v1/contacts/{userId}/block`
- **Auth**: Bearer
- **Response (`200`)**: `{ "status": "ok" }`

---

### 3.6 File Transfers (Signaled Metadata Lifecycle)

#### `POST /api/v1/transfers`
- **Auth**: Bearer
- **Request**:
```json
{
  "recipient_id": "u-2",
  "file_name": "report.pdf",
  "mime_type": "application/pdf",
  "file_size": 4096,
  "checksum": "sha256hex..."
}
```
- **Response (`200`/`201`)**: `TransferDto`

#### `GET /api/v1/transfers`
- **Auth**: Bearer
- **Response (`200`)**: `{ "transfers": [ TransferDto ] }`

#### `GET /api/v1/transfers/{transferId}`
- **Auth**: Bearer
- **Response (`200`)**: `TransferDto`

#### `POST /api/v1/transfers/{transferId}/accept`
- **Auth**: Bearer
- **Response (`200`)**: `TransferDto`

#### `POST /api/v1/transfers/{transferId}/reject`
- **Auth**: Bearer
- **Response (`200`)**: `TransferDto`

#### `POST /api/v1/transfers/{transferId}/complete`
- **Auth**: Bearer
- **Request**: `{ "checksum": "sha256hex...", "bytes_transferred": 4096 }`
- **Response (`200`)**: `TransferDto`

---

## 4. WebSocket Protocol (`/ws`)

### 4.1 Standard Event Envelope

Every client-to-server and server-to-client frame uses this JSON envelope:

```json
{
  "event": "<event_name>",
  "event_id": "<uuid>",
  "timestamp": "<RFC3339_UTC>",
  "payload": {}
}
```

Unknown event names are parsed into `WsIncomingEvent.Unknown` without failing the socket; malformed envelopes are safely dropped and logged without crashing.

### 4.2 Connection Lifecycle & Reconnection

1. Client calls `POST /api/v1/auth/ws-ticket` with `Authorization: Bearer <access_token>`.
2. Client opens OkHttp WebSocket to `<webSocketUrl>?ticket=<rfc3986_encoded_ticket>` (e.g. `wss://chat.asrafmansuri.com.np/ws?ticket=...`) and immediately discards the single-use ticket.
3. On socket open, client enters `ConnectionState.AUTHENTICATING` and waits for the server's `auth.success` frame (never displaying `ONLINE` beforehand).
4. On `auth.success`, client enters `ConnectionState.AUTHENTICATED` (`ONLINE`), flushes queued outgoing frames (`OutgoingEventQueue`), emits `authenticatedEvents` to resubscribe contact presence & sync pending local outbox messages, and starts the configurable heartbeat watchdog (`ping` every `N` seconds, default `30s`; reconnects if no `pong` arrives within `2 * N + 5s`).
5. On `auth.error`:
   - Terminal codes (`DEVICE_REVOKED`, `ACCOUNT_SUSPENDED`, `SESSION_REVOKED`, `INVALID_CREDENTIALS`, `TOKEN_REVOKED`) stop auto-reconnect immediately, preserve `ConnectionState.FAILED`, and emit a session revocation alert.
   - Live Go gateway payloads using `{"error": "..."}` or `{"code", "message"}` are surfaced via `WsErrorPayload.resolvedMessage`, attempt `TokenRefreshCoordinator.refreshIfNeeded()`, and schedule reconnection.
6. HTTP handshake failures (`200 text/html`, `401`, `403`, `404`, `500–599`) are classified explicitly: `200`/`404` or rejected `403` halt reconnection into `ConnectionState.FAILED`; `401` and `5xx` surface explicit error reasons and trigger refresh/backoff reconnect.
7. Network drops / socket failures transition to `ConnectionState.RECONNECTING` using bounded exponential backoff with jitter: `min(1000 * 2^min(attempt, 6) + rand(250..1250), 60000)` ms. Connectivity changes via `ConnectivityManager.NetworkCallback` reset attempts and reconnect immediately when online.

### 4.3 Event Catalog

| Event | Direction | Payload Fields | Purpose & Ack Behavior |
|---|---|---|---|
| `auth.success` | Server → Client | `user_id`, `device_id`, `connection_id` | Transitions socket to `AUTHENTICATED` (`ONLINE`) |
| `auth.error` | Server → Client | `error` or `code`, `message` | Handles fatal revocation or triggers refresh/reconnect |
| `ping` | Client → Server | `{}` | Application-level keepalive probe |
| `pong` | Server → Client | `{}` | Resets heartbeat watchdog timer |
| `presence.subscribe` | Client → Server | `user_ids: string[]` | Subscribes to contact online/offline events |
| `presence.update` | Server → Client | `user_id`, `device_id?`, `status`, `last_seen?` | Updates peer conversation presence status |
| `message.send` | Client → Server | `message_id`, `recipient_id`, `sender_device_id`, `recipient_device_id?`, `content_type`, `ciphertext`, `encryption_version` | Sends AES-256-GCM encrypted payload (X25519 + HKDF-SHA256) |
| `message.receive` | Server → Client | `message_id`, `sender_id`, `sender_device_id`, `recipient_id`, `content_type`, `ciphertext`, `encryption_version`, `sent_at` | Client decrypts locally, stores in Room, and immediately replies with `message.ack` (`status: "received"`) |
| `message.ack` | Client → Server | `message_id`, `status` | Acknowledges receipt (`"received"`) or read (`"read"`) |
| `message.delivered` | Server → Client | `message_id`, `recipient_device_id?`, `status` | Updates outgoing message status to `DELIVERED` |
| `message.read` | Client → Server | `message_id`, `reader_id?` | Updates outgoing message status to `READ` |
| `message.error` | Server → Client | `message_id?`, `code`, `message` | Marks message `FAILED` for user retry |
| `typing.start` / `typing.stop` | Client → Server | `recipient_id` | Typing indicator sent during composition |
| `typing.update` | Server → Client | `user_id`, `is_typing?` | Updates peer typing status in thread |
| `call.offer` | Client → Server | `call_id`, `recipient_id`, `call_type` (`audio`/`video`), `sdp` | Initiates WebRTC audio/video offer |
| `call.incoming` | Server → Client | `call_id`, `caller_id`, `call_type`, `sdp` | Surfaces incoming call screen + foreground ringing notification |
| `call.answer` | Client → Server | `call_id`, `sdp` | Sends callee WebRTC SDP answer |
| `call.answered` | Server → Client | `call_id`, `sdp` | Delivers remote SDP answer to caller |
| `call.ice_candidate` | Bidirectional | `call_id`, `candidate`, `sdp_mid`, `sdp_mline_index` | Exchanges trickle ICE candidates |
| `call.end` | Client → Server | `call_id`, `reason?` | Hangs up, declines, or signals busy |
| `call.ended` | Server → Client | `call_id`, `reason?` | Tears down WebRTC `PeerConnection` & records `CallHistoryEntity` |
| `call.error` | Server → Client | `call_id?`, `code`, `message` | Handles call signaling error & resets call state |
| `file.offer` | Client → Server | `transfer_id`, `recipient_id`, `file_name`, `mime_type`, `file_size`, `checksum` | Offers P2P DataChannel transfer (`SHA-256` checksum included) |
| `file.incoming` | Server → Client | `transfer_id`, `sender_id`, `file_name`, `mime_type`, `file_size`, `checksum` | Prompts user with `IncomingFileRequestScreen` |
| `file.accept` / `file.reject` / `file.cancel` | Bidirectional | `transfer_id`, `reason?` |Coordinates consent & WebRTC DataChannel initiation |
| `file.progress` | Bidirectional | `transfer_id`, `bytes_transferred`, `total_bytes?` | Reports P2P chunked progress |
| `file.complete` | Bidirectional | `transfer_id`, `reason?` | Confirms SHA-256 verified transfer completion |
| `file.status` | Server → Client | `transfer_id`, `status`, `message?` | Syncs server-side transfer state changes |
| `file.error` | Server → Client | `transfer_id?`, `code`, `message` | Marks transfer failed with safe reason |
