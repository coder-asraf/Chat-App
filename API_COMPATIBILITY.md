# CipherLink Backend API Compatibility Specification

This document specifies the exact REST and WebSocket protocol implemented by the **CipherLink Android** client to interoperate with the Go private communication backend.

---

## 1. Transport, Base URL, & Authentication Model

- **REST Base URL**: Configurable per server profile via `ServerConfigScreen`, normalized to end with `/api/v1/` (e.g. `https://chat.example.com/api/v1/`).
- **WebSocket URL**: Configurable per server profile (e.g. `wss://chat.example.com/api/v1/ws`).
- **TLS Policy**: HTTPS/WSS is enforced by default. Plaintext HTTP/WS is rejected unless **Trusted LAN / Dev Mode** (`allowInsecure = true`) is explicitly enabled for local/private hosts (`10.0.2.2`, `localhost`, `127.0.0.1`, `192.168.x.x`, `10.x.x.x`, `172.16–31.x.x`).
- **REST Authentication**: `Authorization: Bearer <access_token>` header attached automatically to all protected endpoints. Token refresh (`POST /auth/refresh`) uses a synchronized `Mutex` in `TokenRefreshCoordinator` and OkHttp `Authenticator` (`SynchronizedTokenAuthenticator`) for transparent refresh token rotation on HTTP `401`.
- **WebSocket Authentication**: Single-use WebSocket ticket obtained via `POST /auth/ws-ticket` (short-lived, e.g. 30s), transmitted in the first JSON frame `{ "event": "auth", ... }` immediately after socket open. No JWTs are ever sent in WebSocket query parameters or upgrade headers.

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
  "status": "ok",
  "version": "1.4.0",
  "uptime_seconds": 120
}
```

#### `GET /api/v1/server/info`
- **Auth**: None
- **Response (`200`)**:
```json
{
  "name": "GoPrivate Node",
  "version": "1.4.0",
  "description": "Optional server description",
  "registration_enabled": true,
  "max_file_size_bytes": 104857600
}
```

#### `GET /api/v1/server/features`
- **Auth**: None
- **Response (`200`)**:
```json
{
  "registration": true,
  "messaging": true,
  "voice_calls": true,
  "video_calls": true,
  "file_transfer": true,
  "webrtc_data_channel": true,
  "relay_fallback": false,
  "push_notifications": false,
  "e2ee": true
}
```

#### `GET /api/v1/server/rtc-config`
- **Auth**: None
- **Response (`200`)**:
```json
{
  "ice_servers": [
    { "urls": ["stun:stun.example.com:3478"] },
    { "urls": ["turn:turn.example.com:3478"], "username": "u", "credential": "p" }
  ]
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

## 4. WebSocket Protocol (`/api/v1/ws`)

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
2. Client opens WebSocket to `<webSocketUrl>`.
3. On open (`ConnectionState.AUTHENTICATING`), client sends `{ "event": "auth", "payload": { "ticket": "..." } }` and immediately discards the single-use ticket.
4. On `auth.success`, client enters `ConnectionState.AUTHENTICATED`, flushes queued outgoing frames (`OutgoingEventQueue`), emits `authenticatedEvents` to resubscribe contact presence & sync pending local outbox messages, and starts the configurable heartbeat watchdog (`ping` every `N` seconds, default `30s`; reconnects if no `pong` arrives within `2 * N + 5s`).
5. On `auth.error`:
   - Terminal codes (`DEVICE_REVOKED`, `ACCOUNT_SUSPENDED`, `SESSION_REVOKED`, `INVALID_CREDENTIALS`, `TOKEN_REVOKED`) stop auto-reconnect immediately, preserve `ConnectionState.FAILED`, and emit a session revocation alert.
   - Non-terminal auth errors attempt `TokenRefreshCoordinator.refreshIfNeeded()` and schedule reconnection.
6. Network drops / socket failures transition to `ConnectionState.RECONNECTING` using bounded exponential backoff with jitter: `min(1000 * 2^min(attempt, 6) + rand(250..1250), 60000)` ms. Connectivity changes via `ConnectivityManager.NetworkCallback` reset attempts and reconnect immediately when online.

### 4.3 Event Catalog

| Event | Direction | Payload Fields | Purpose & Ack Behavior |
|---|---|---|---|
| `auth` | Client → Server | `ticket` | First-frame ticket authentication |
| `auth.success` | Server → Client | `user_id`, `device_id`, `connection_id` | Transitions socket to `AUTHENTICATED` |
| `auth.error` | Server → Client | `code`, `message` | Handles fatal revocation or triggers refresh/reconnect |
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
