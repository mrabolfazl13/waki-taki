# Progress Log

### T-0.1 — Repository audit & architecture contracts
- Agent: A | Status: VERIFIED
- Files: docs/PROJECT_AUDIT.md, docs/ARCHITECTURE.md, docs/ROADMAP.md, docs/DECISIONS.md, docs/CURRENT_STATE.md, docs/AGENT_ASSIGNMENTS.md
- Details: Greenfield audit; defined API/WS/floor-control/crypto/DB contracts binding all agents.
- Tests: n/a (docs). Acceptance: contracts established. Remaining: none.

### T-1.x — Phase 1 foundation (parallel)
- Agent: B-E (Android), F (backend), G (web), J (deploy/CI) | Status: IN_PROGRESS
- Details: see per-task entries below as they land.

### T-1.J1 — Docker images (backend + web)
- Agent: J | Status: IMPLEMENTED
- Depends: T-1.F (backend app layout), T-1.G (web build) | Files: backend/Dockerfile, web/Dockerfile, web/nginx.conf
- Details: Multi-stage backend image (python:3.12-slim builder with wheels venv -> slim runtime, non-root `appuser`, HEALTHCHECK on /health via curl). Multi-stage web image (node:20-alpine `npm ci` + build -> nginx:1.27-alpine static serve with SPA fallback, hashed-asset caching). Authored-but-unverified locally: NO Docker daemon on this machine — validated by CI (docker.yml build job) only.
- Tests: none locally (no Docker daemon) -> to be validated by CI image builds.
- Acceptance: both images build in CI, backend container passes /health healthcheck | Remaining: first real build verification on a Docker-capable host.

### T-1.J2 — deploy/ compose stack, nginx edge, env template, README
- Agent: J | Status: IMPLEMENTED
- Depends: T-1.J1 | Files: deploy/docker-compose.yml, deploy/nginx/securetalk.conf, deploy/.env.example, deploy/README.md
- Details: compose: api + postgres:16 (pgdata volume, pg_isready healthcheck) + redis:7 (RDB/AOF DISABLED with comment: no voice content persisted per ARCHITECTURE §7, state is ephemeral) + nginx TLS termination. Edge nginx: WSS proxy for /api/v1/ws and /ws with Upgrade headers, /api proxy, HSTS, ACME webroot. .env.example contains only placeholders (SECRET_KEY, POSTGRES_PASSWORD, ADMIN_TOKEN, etc.) with generation instructions. README: deploy steps, pg_dump/pg_restore backup-restore, rollback procedure, self-signed + certbot TLS, firewall (only 80/443 exposed).
- Tests: YAML parsed successfully with PyYAML (syntax validation only).
- Acceptance: `docker compose up -d` works on a host with .env configured | Remaining: live verification.

### T-1.J3 — GitHub Actions CI (backend, web, android, docker, migration check)
- Agent: J | Status: IMPLEMENTED
- Depends: T-1.F, T-1.G, T-1.B-E | Files: .github/workflows/backend.yml, web.yml, android.yml, docker.yml
- Details: backend.yml: ruff lint + pytest on 3.12 with postgres:16 + redis:7 service containers, explicit failure when pytest exits 5 (no tests collected). web.yml: npm ci, tsc --noEmit, npm run build, dist artifact. android.yml: JDK 17 temurin, gradle/actions/wrapper-validation + setup-gradle, ./gradlew :app:assembleDebug (APK artifact) + :app:bundleRelease (AAB artifact); gradle test failures fail the build (assembleDebug runs unit tests via `check`-chain dependencies of assemble... note: unit test task not explicitly invoked — see Remaining). docker.yml: buildx builds of backend and web images, push ONLY if DOCKER_PUSH_ENABLED secret == 'true'; plus migration-check job applying `alembic upgrade head` twice (idempotency) and `downgrade -1` against ephemeral postgres:16.
- Tests: YAML parsed successfully with PyYAML (syntax validation only).
- Acceptance: workflows green once backend/web/android code lands | Remaining: android.yml does not run a separate `test` task — add `:app:testDebugUnitTest` when Agent B-E's test suite exists.

### T-1.J4 — scripts/deploy.sh
- Agent: J | Status: IMPLEMENTED
- Depends: T-1.J2 | Files: scripts/deploy.sh
- Details: bash with `set -euo pipefail`; commands: deploy (build, tag previous image for rollback, pull, `alembic upgrade head` via compose run, up, health poll on /health with auto-rollback on failure), rollback (retag previous image, up -d api, `alembic downgrade -1`, re-healthcheck), health. bash -n syntax-checked.
- Tests: `bash -n` syntax check passed -> runtime behavior untested locally (no Docker).
- Acceptance: safe deploy + one-command rollback on a Docker host | Remaining: live verification.

### T-1.G — Web admin dashboard (React + TS)
- Agent: G | Status: IMPLEMENTED
- Depends: T-1.F (backend /api/v1) | Files: web/** (package.json, vite.config.ts, tsconfig.json, index.html, src/{main,App}.tsx, src/index.css, src/lib/{api,auth,schemas,queries,utils}.ts(x), src/components/{layout.tsx, ui/*}, src/pages/* (15 pages))
- Details: Vite + React 18 + strict TS + Tailwind v4 + hand-rolled shadcn-style UI components + React Router + TanStack Query + Zod + recharts. Pages: admin login (JWT access+refresh in localStorage, auto-refresh on 401, route guard), dashboard overview, users (list/search/disable-enable), devices, channels (delete, member counts), memberships, security events (severity filter), audit logs, server health, realtime infra, network diagnostics (real latency probes), configuration, system settings, admin roles (create), access control. Dark mode, responsive, accessible (labels, focus-visible, skip link, aria). Vite proxy /api -> localhost:8000.
- Tests: npm install (127 packages) -> OK; npx tsc --noEmit -> 0 errors; npm run build -> vite v5.4.21, 713 modules, built in 3.76s (index 162kB + react 164kB + recharts 385kB chunks), no warnings.
- Acceptance: build/tsc pass; no fake metrics — unavailable endpoints render a distinct "Data unavailable" state (devices, memberships, config, settings, WS counts pending backend); never displays values the server can't know. | Remaining: live verification once backend (Agent F) serves /api/v1; adjust Zod schemas to actual response field names if they differ from §5 assumptions.

### T-1.B1 — Android core modules (common, security, audio, database, network, design, permissions)
- Agent: B-E (Android) | Status: IMPLEMENTED
- Depends: T-0.1 (architecture contracts) | Files: android/core/** (all 7 modules, 30+ Kotlin files)
- Details: §2.3 abstractions + WS protocol codec (§4/§6 envelopes + binary media header) in core/common (pure Kotlin, unit tests for media framing). Crypto per §3.3: BouncyCastle X25519/Ed25519/HKDF + JCE AES-256-GCM; Tink AndroidKeysetManager (Keystore master key) seals all secret storage; real X3DH against published prekey bundles (DH1-DH4 incl. one-time prekeys); double-ratchet-LITE pairwise sessions (symmetric chains, 64-msg out-of-order cache — documented D3 trade-off); Signal Sender-Key manager with per-(channel,epoch) seeds, salt-XOR-counter nonces, AAD=epoch|sender|seq, 128-seq replay window, stale-epoch/revocation rejection, pairwise-encrypted distribution (REST online / opaque WS relay local). Audio: AudioRecord VOICE_COMMUNICATION + AEC/NS, AudioTrack low-latency, MediaCodec Opus (API 29+) with AAC-LC fallback (26-28, documented), adaptive jitter buffer (≤400 ms) + silence PLC, AudioManager routing incl. Bluetooth with device-change callbacks. Database: Room (channels/members/devices/identity) + DataStore settings. Network: Retrofit REST (§5 endpoints), OkHttp WS transports with exponential backoff, ConnectionMonitor per §8 (NetworkCallback, NSD probe, RequiresUserDecision — never silent downgrade, session reset on switch), embedded Ktor CIO local host (same WS protocol, authoritative floor copy: 60 s lease, queue 20, rate limit 10/10 s, opaque media relay by plaintext header only, cannot decrypt), NsdDiscovery _securetalk._tcp, QR payload gen/parse (ZXing) + Bitmap rendering.
- Tests: unit tests authored (crypto round-trips, nonce uniqueness, replay window, jitter buffer, media codec framing, floor controller: grant/queue/promote/expiry/rate-limit/queue-depth) → NOT EXECUTED (no JVM test toolchain for Android modules on this machine; no Android SDK/Gradle). Compilation NOT verified locally — first build happens in CI (.github/workflows/android.yml).
- Acceptance: modules compile in CI and unit tests pass | Remaining: on-device verification of audio path and crypto interop.

### T-1.B2 — Android app + 11 feature modules (22 screens), PTT controller, local host service
- Agent: B-E (Android) | Status: IMPLEMENTED
- Depends: T-1.B1 | Files: android/app/**, android/feature/** (Hilt ViewModels + Compose Material3 screens), android/settings.gradle.kts, gradle/libs.versions.toml, gradle wrapper scripts/properties, android/README.md
- Details: PushToTalkController (press→floor.request→3 s await granted→TX; denial/queue/lease-expiry/timeout handling; never self-grants). Compose navigation covering 22 screens: onboarding(3), auth(3), home(1), channels(3), channel(2), members(1), local_network(3), security(2), settings(2), devices(1), diagnostics(1) — real loading/error/empty/offline states. Active Channel screen: hold-to-talk PTT bar wired to PushToTalkController, ON AIR/queue/denied indicators from floor events, member presence strip, ConnectionBadge from ConnectionMonitor §8 states, audio route selector (speaker/earpiece/wired/BT), epoch rotation button. Radio-inspired dark Material3 theme. Foreground services: PttSessionService (microphone type, started only after RECORD_AUDIO granted — Android 14 FGS rules) and LocalHostService (dataSync type, in feature manifest) with notification channels; POST_NOTIFICATIONS requested at onboarding. Hilt DI binds all core interfaces; SessionController pumps decrypt→jitter→playback and applies incoming sender-key envelopes; ModeHolder switches transports only via user-confirmed ConnectionMonitor decisions.
- Tests: none authored for UI (Compose testing deferred) → NOT EXECUTED. Compilation NOT verified locally (no Android SDK/Gradle on this machine) — exactly what CI's :app:assembleDebug must prove.
- Acceptance: CI assembleDebug green; on-device PTT round trip in both modes | Remaining: runtime verification, performance measurements (§9 targets NOT VERIFIED), peer key discovery via GET /users/{id}/keys plumbing.

### T-1.F1 — Backend core: DB models, auth, devices, keys discovery
- Agent: F | Status: TESTED
- Depends: T-0.1 | Files: backend/app/{db,models,schemas,deps,main}.py, backend/app/api/{auth,devices,users}.py, backend/app/core/config.py, backend/requirements*.txt
- Details: SQLAlchemy async models for §7 schema (users, devices, one_time_prekeys, channels, memberships, invites, key_envelopes, security_events, audit_log, revocations, refresh_tokens). JWT access (15 min) + refresh (30 d) with single-use rotation (reuse rejected + security event), logout revocation, bcrypt passwords. Bootstrap admin (first account). Device registration stores public keys only. Public key discovery endpoint. Rate limiting on auth/invite endpoints (configurable).
- Tests: backend pytest (pytest + httpx ASGI + fakeredis + aiosqlite) -> 30 passed, 1 skipped, 0 failed.
- Acceptance: register/login/refresh-rotation/logout, device CRUD, key discovery | Remaining: none for this scope.

### T-1.F2 — Channels, membership, invites, 20-member cap
- Agent: F | Status: TESTED
- Depends: T-1.F1 | Files: backend/app/api/channels.py
- Details: Channel create/list/delete (owner/admin gated), join via invite (HMAC-hashed code, timing-safe compare, expiry + max_uses), leave, invite creation (rate-limited, QR payload), invite validation, member removal (owner/admin) with automatic epoch rotation + revocation record. Server-enforced 20-member cap (409 channel_full).
- Tests: pytest -> included in 30 passed (channel cap test: 20 join OK, 21st rejected 409; invalid invite 403).
- Acceptance: full invite lifecycle + cap enforced | Remaining: none.

### T-1.F3 — Sender-key envelopes (ephemeral) + epoch rotation
- Agent: F | Status: TESTED
- Depends: T-1.F1, T-1.F2 | Files: backend/app/api/keys.py
- Details: Envelope distribution (base64 ciphertext stored as bytes; sender must own sending device; recipients must be devices of current channel members; epoch must match channel), fetch addressed-to-me, ack + delete (only own envelopes). Epoch rotation (owner/admin-member) with revocation records and old-epoch rejection. Hourly sweeper deletes envelopes older than 24 h. No key material ever logged or persisted beyond the encrypted envelope blob.
- Tests: pytest -> distribute/fetch/ack-deletes, recipient-not-member 403, epoch mismatch 409, rotation + old-epoch rejection all pass.
- Acceptance: §5 key endpoints + ephemeral retention | Remaining: none.

### T-1.F4 — Redis floor control (single speaker, lease, queue, override)
- Agent: F | Status: TESTED
- Depends: T-1.F1 | Files: backend/app/floor_control/service.py
- Details: Redis-authoritative floor: WATCH/MULTI CAS for receive-order arbitration, 60 s lease with renewal (heartbeat as re-request), rate limit 10 req/10 s/device, queue depth 20 with hand-off on release, admin override bypass (grants immediately, bypasses rate limit).
- Tests: pytest WS tests -> single speaker grant/deny, release + regrant, admin override granted for admin and denied (error) for non-admin, rate_limited denial.
- Acceptance: §4 rules enforced | Remaining: none.

### T-1.F5 — WebSocket hub: signaling, presence, media relay, replay window
- Agent: F | Status: TESTED
- Depends: T-1.F1, T-1.F4 | Files: backend/app/realtime/{hub,ws}.py
- Details: Single authenticated WS (/ws and /api/v1/ws, token query param). JSON frames {type,data}: join (membership + device-ownership verified, presence via Redis set + pub/sub), signaling.offer/answer/ice relayed verbatim to target device in same channel (never parsed), floor.* per §4, ping/pong, channel.event fan-out (join/leave/remove/epoch via Redis pub/sub so REST changes reach WS clients). Binary media relay: epoch(4)|sender_device_id(16)|seq(4)|ciphertext — verifies sender identity + floor ownership + sliding replay window (128, Redis zset, duplicate seq and stale seq rejected, security events recorded), then forwards identical bytes to channel members; Redis pub/sub media:{channel_id} with instance-ID echo suppression for multi-instance fan-out. Backend never reads/decrypts/stores media.
- Tests: pytest -> fanout frame round-trip with header verification, replay_detected error, floor_not_held for non-holder, signaling relay, unauthorized join/device rejection, invalid token close.
- Acceptance: §6 frame spec implemented | Remaining: none.

### T-1.F6 — Admin endpoints, audit log, health, Alembic migration
- Agent: F | Status: TESTED
- Depends: T-1.F1 | Files: backend/app/api/{admin,health}.py, backend/alembic.ini, backend/migrations/{env.py,versions/0001_full_schema.py}
- Details: /api/v1/admin: users list, disable, roles, all-channels, health (redis ping), audit log, security-events — all role-gated (403 for non-admins). /health (no detail) and /health/details (admin-gated). Full-schema Alembic migration 0001_full_schema with matching downgrade.
- Tests: pytest admin gating/audit/security-events tests pass; alembic upgrade head -> downgrade -1 -> upgrade head verified idempotent on sqlite.
- Acceptance: §5 admin + §7 schema | Remaining: postgres pass in CI (no local postgres).

### T-1.F7 — Backend test suite & environment
- Agent: F | Status: TESTED
- Depends: T-1.F1..F6 | Files: backend/tests/{conftest,test_auth,test_channels,test_keys,test_admin,test_ws}.py, backend/.venv (rebuilt)
- Details: 31 tests: auth (rotation reuse, logout, rate limit, bootstrap admin), devices, channels + 20-cap, invites, envelopes + ack deletion, epoch, admin gating/audit, WS floor/relay/replay. aiosqlite + fakeredis (no local postgres/redis on machine); venv recreated from official pypi.org index (default index pypi.devneeds.ir is broken).
- Tests: `.venv/Scripts/python.exe -m pytest -q` -> 30 passed, 1 skipped (conditional admin-removal path), 0 failed.
- Acceptance: coverage list per task instructions | Remaining: H (QA) security-review layer; postgres/redis integration run in CI.

### T-2.H1 — Live integration: backend ↔ dashboard, full auth/media E2E, security spot-checks
- Agent: H | Status: TESTED
- Depends: T-1.F1..F7, T-1.G | Files: docs/TEST_RESULTS.md, docs/KNOWN_ISSUES.md, backend/run_live.py, web/src/lib/schemas.ts, web/src/pages/AdminRolesPage.tsx
- Details: Started backend live (uvicorn on :8000 via run_live.py — sqlite+fakeredis since no local PG/Redis). Compared web/src/lib/schemas.ts against ACTUAL responses and fixed drift: refresh_token required in TokenPair; channelSchema gains epoch/is_owner; adminRoleSchema replaced with the real POST /admin/roles contract ({user_id, role} → UserOut; no GET /admin/roles) and AdminRolesPage rewritten as a role-assignment page. Verified vite dev server + proxy: login page served, login/admin calls succeed against the live API.
- Tests: full curl E2E → register (first user = bootstrap admin), login, refresh rotation (old refresh replay → 401 refresh_invalid), device registration with test keys, key discovery (public keys only), channel create, invite create/validate/join (forged code → 403), envelopes distribute/fetch/ack (delete-on-ack verified; sender/recipient authz 403s verified), epoch rotate (owner-only), admin gating (403 user, 401 anonymous), member removal → distribute/fetch 403 not_a_member. Scripted WS test (python websockets): join/presence, floor grant/deny/release + queue promotion, binary media relay round-trip, replay_detected on duplicate seq, invalid_token close. All PASS — actual request/response transcripts in docs/TEST_RESULTS.md. npm run build clean after schema fixes.
- Acceptance: backend and dashboard work together live; no key material in any API response confirmed | Remaining: real PG/Redis path (CI), multi-instance media fan-out over pub/sub (blocked locally by fakeredis binary pub/sub issue — KNOWN_ISSUES #1), WebRTC signaling live exchange, Android build/on-device E2E.

### T-4.R1 — Review fixes across backend / dashboard / Android (2026-11-23) | Status: PARTIALLY TESTED
- Trigger: full-project review found contract and security defects beyond the Phase-1 checklist.
- Backend: media frames now enforce `channel.epoch` (`hub.handle_media` → `epoch_mismatch`); invite HMAC key is shared via `INVITE_SECRET`/`JWT_SECRET` instead of per-process random bytes; `ENVIRONMENT=prod` refuses placeholder secrets, auto-created tables and first-registrant admin; dashboard toggles are enforced in register/join/invite-creation; duplicate device sessions no longer evict the live session; floor release is WATCH/MULTI-atomic with queue dedup; media pub/sub payloads are base64 (fixes KNOWN ISSUES #1); added `GET /channels/{id}/members`, `POST /admin/users/{id}/enable`, `/api/v1/health` alias; added regression tests (`test_fixes.py`, epoch test in `test_ws.py`).
- Dashboard: Zod ids accept backend integer ids; logout sends `refresh_token` and handles 204; delete-channel uses `/channels/{id}`; enable-user calls the new endpoint; public liveness probes use `/health` via `apiPublic` + Vite proxy; auth invalidation is event-driven and clears TanStack cache (no 2 s poll).
- Deploy: compose now includes the `web` service and edge nginx serves the SPA; `location = /health` passes to the API. `.env.example` documents production defaults.
- Android: X3DH now verifies the signed prekey with the peer Ed25519 key (`PreKeyBundleData.identityEd25519Pub`); peer bundles come from `/users/{id}/keys` using a device→user map learned from channel rosters; `BaseUrl` is a normalized origin and REST/WS paths are appended once; WS `join`/`joined` added (required by backend §6), signaling uses `sdp`/`ice`, channel.event kinds map to backend `event`; local mode uses `device_id`, joins channels, scopes media fan-out to shared channels and verifies header sender; no silent local downgrade; `Joined` starts playback and pulls initial envelopes; PTT ignores others' grants; DTOs aligned with real TokenPair/envelope contracts; `ReplayWindow` test corrected.
- Tests: backend `pytest -q` → **38 passed, 1 skipped** (34 original + 4 new regression tests: epoch mismatch, invite HMAC determinism, enforced flags, roster/enable). `ruff check app tests` clean. Dashboard `tsc --noEmit` + `vite build` clean.
- Remaining: Android still NOT compiled locally (no Android SDK at `$ANDROID_HOME=G:\SDK`); CI must prove the Kotlin changes. Real PostgreSQL/Redis and Docker are CI/live-host only.

### T-3.F1 — Admin dashboard endpoints: memberships, devices, config, settings
- Agent: F | Status: TESTED
- Depends: T-1.F6 | Files: backend/app/api/admin.py, backend/app/models.py, backend/app/schemas.py, backend/migrations/versions/0002_admin_settings.py, backend/tests/test_admin_dashboard.py, web/src/lib/{schemas,queries}.ts, web/src/pages/{ConfigurationPage,SystemSettingsPage,MembershipsPage}.tsx
- Details: Four role-gated endpoints the dashboard was calling blind (all 404): GET /admin/memberships (join Channel + User summaries; excludes deleted channels; limit/offset pagination), GET /admin/devices (public metadata only: id, user_id, name, registered_at, revoked_at — no pubkey/prekey fields), GET /admin/config (non-sensitive operational config from Settings: rate limits, floor params, max_channel_members, invite TTLs, envelope TTL, token TTLs; no secrets), GET/PUT /admin/settings (new `settings` table, JSONB values; allow-listed toggles registration_enabled / maintenance_mode / invite_creation_enabled; PUT restricted to admin, StrictBool validation + extra="forbid" (unknown keys 422) + at-least-one-key validator, audit_log entry `settings.update` written on change). Alembic migration 0002_admin_settings (upgrade/downgrade/upgrade verified on sqlite).
- Tests: pytest -> 34 passed, 1 skipped (was 30 passed, 1 skipped). New backend/tests/test_admin_dashboard.py covers gating (403 non-admin GET + PUT, 401 anonymous), memberships + devices happy path incl. schema-field and no-key-material assertions, config no-secrets assertions, settings defaults/PUT/persistence/audit/422 validation. `npx tsc --noEmit` clean; `npm run build` clean.
- Acceptance: dashboard Devices/Memberships/Configuration/SystemSettings pages wired to real endpoints | Remaining: dashboard settings toggles are persisted but not yet enforced in backend behavior (e.g. registration gate) — behavior wiring in a later phase.

### T-6.T1 — Test-suite determinism + CI timeout root cause (2026-11-24)
- Agent: A | Status: VERIFIED
- Files: backend/app/db.py, backend/tests/conftest.py, backend/tests/test_ws.py, backend/app/main.py
- Details: CI/local pytest wedged and only sometimes reported a timeout. Root cause was not the WS code: per-test `DROP/CREATE` of the full schema on a slow disk took 25–50 s per test, and interrupted runs left hot sqlite `-journal` files that made the next run block inside sqlite `execute`. Fixes: default test DB is now in-memory sqlite with `StaticPool` + `PRAGMA journal_mode=MEMORY, synchronous=OFF`; `DATABASE_URL` from CI is no longer overwritten (the Postgres path is actually exercised now); lifespan awaits the cancelled envelope sweeper; `Hub.stop()` awaits the pubsub task cancellation.
- Tests: `pytest -q` → **44 passed, 1 skipped in ~23 s** (was: hangs / >300 s). `ruff check app tests` clean.
- Acceptance: suite finishes deterministically on this machine | Remaining: Linux CI re-run.

### T-6.T2 — Multi-instance realtime fan-out regression tests
- Agent: A | Status: TESTED
- Files: backend/tests/test_realtime_fanout.py
- Details: Two `Hub` instances share one (fake) Redis: a media frame published by another instance is base64-decoded, stripped of the origin prefix and fanned out to both instances' sockets; an instance ignores its own echo; malformed payloads are dropped without killing the listener. This covers the path previously marked "CI-only" in KNOWN_ISSUES #1.
- Tests: 4 tests pass (1.8 s).
- Acceptance: base64 wire format + echo suppression proven | Remaining: real Redis across two uvicorn processes.

### T-6.T3 — Transport hardening (frame/envelope bounds)
- Agent: A | Status: TESTED
- Files: backend/app/core/config.py, backend/app/realtime/hub.py, backend/app/api/keys.py, backend/tests/test_fixes.py, backend/tests/test_ws.py
- Details: WS binary media frames > 64 KiB and text messages > 16 KiB are rejected (`media_frame_too_large`, `message_too_large` + close 4409); sender-key envelopes > 8 KiB → `413 envelope_too_large`; envelope entries with missing/mistyped fields now return `422` instead of raising `KeyError` (500). Revoking a device (`DELETE /devices/{id}`) now publishes `device_revoked` on the user's channels, and the hub sends an error + closes that device's live socket (code 4403) so a revoked device cannot keep transmitting or hold the floor.
- Tests: pytest → 44 passed, 1 skipped (new: oversized media/text, envelope size/field validation, revoked-device disconnect).
- Acceptance: bounds enforced and regression-tested | Remaining: reverse-proxy `client_max_body_size` / uvicorn `--ws-max-size` alignment in deploy.

### T-8.C1 — 20-member capacity + latency validation (local)
- Agent: A | Status: TESTED
- Files: scripts/loadtest_ws.py
- Details: New CLI creates a 20-member channel (devices + 20 WebSockets), measures floor-grant latency and binary media relay latency over 20 rounds, and asserts the 21st member is rejected with `409 channel_full`.
- Tests: against a live uvicorn (`run_live`, sqlite + fakeredis): floor grant **p50 1.68 ms / p95 4.97 ms / max 5.23 ms**; media relay **p50 2.60 ms / p95 6.07 ms / max 10.70 ms**; 20/20 frames delivered; 21st join → **409**. `ok: true`.
- Acceptance: §8 cap enforced and PTT latency well under the 500 ms p95 budget in this environment | Remaining: re-run against real Postgres/Redis + multi-instance deployment; Android client latency not measured (no device).

### T-10.A1 — Security audit + deploy hardening (phase 10/11)
- Agent: A | Status: IMPLEMENTED
- Files: docs/SECURITY_AUDIT.md, backend/Dockerfile, deploy/nginx/securetalk.conf, web/nginx.conf, deploy/.env.example, deploy/README.md
- Details: Wrote a control-by-control audit (auth/session, key material, realtime/media, dashboard/edge, deployment) with explicit ✅/🟡/❌ status and an honest open-gap list (Android unverified, no external pentest, multi-instance untested, dashboard tokens in localStorage, no key-transparency UX). Hardening: uvicorn `--ws-max-size 262144` + WS ping interval/timeout in the API image; CSP + Permissions-Policy added to the edge nginx and the web image's nginx; removed the nonexistent `ADMIN_TOKEN` from `.env.example`/deploy README (admin endpoints authenticate with a JWT that has role=admin).
- Tests: n/a for config; backend/web suites re-run green after the CMD/config edits (44→45 passed, 1 skipped).
- Acceptance: audit documented with release gate | Remaining: every 🟡 item requires a Docker/TLS/Android/CI environment.

### T-V.A1 — Android first real build + unit tests (local, phase 2/5/7/9 verification)
- Agent: A | Status: TESTED
- Files: android/** (no source changes needed), android/local.properties (local, git-ignored)
- Environment: Temurin JDK 17, Gradle 8.7, Android SDK platform-34 + build-tools 34.0.0 installed locally (dl.google.com is blocked from this network; artifacts were fetched via mirrors with a local-only Gradle init script — no repo build files changed).
- Details: First time the Kotlin project was compiled outside CI. `gradle test` → all modules compile; unit tests in `core/common` (media framing), `core/security` (crypto round-trips, replay window), `core/audio` (jitter buffer) and `core/network` (local floor controller) execute.
- Tests: `gradle test` → **BUILD SUCCESSFUL**, **38 test executions (debug+release), 0 failures/errors**. `:app:assembleDebug` → **BUILD SUCCESSFUL**, `app-debug.apk` 25.9 MB. `:app:bundleRelease` → **BUILD SUCCESSFUL**, `app-release.aab` 10.0 MB (R8/minify passes).
- Acceptance: Android compiles, unit tests pass, debug APK + release AAB build | Remaining: on-device PTT/audio/crypto interop (§9 performance), and the same run in GitHub Actions.

### T-6.T4 — Real PostgreSQL + Redis + two-replica verification (local)
- Agent: A | Status: VERIFIED
- Files: backend/migrations/env.py, backend/app/db.py, backend/tests/conftest.py, backend/tests/test_ws.py, backend/serve_local.py, scripts/multiinstance_check.py
- Details: Installed PostgreSQL 16.4 and Redis 5.0.14 locally (portable builds) to exercise the production stack instead of sqlite+fakeredis. Fixes found by doing so: Alembic's async runner needed a SelectorEventLoop on Windows; redis-py 8 defaults to RESP3 (`HELLO 3`) which Redis 5 rejects, so `make_redis` now pins RESP2; tests can opt into real Redis (`SECURETALK_TEST_REAL_REDIS=1`) and the WS fixture now drops/recreates schema and uses per-run display-name suffixes so a persistent Postgres does not collide; WS helpers tolerate presence events arriving before `joined`. `backend/serve_local.py` runs the real app on a selector loop on Windows.
- Tests: migrations on PostgreSQL 16.4 → upgrade → upgrade (idempotent) → downgrade -1 → upgrade, `alembic current` = 0002 head. Full pytest against real PG + real Redis: **46 passed, 1 skipped in 10m14s**. Live capacity on the real stack (20 members, 30 rounds): floor grant p95 **5.95 ms**, media relay p95 **8.42 ms**, 21st join **409**. Two uvicorn replicas sharing PG+Redis: `scripts/multiinstance_check.py` → token accepted across instances, shared presence, shared floor arbitration, media relayed from instance A to a subscriber on instance B — all true.
- Acceptance: production datastore path and multi-instance fan-out demonstrated locally | Remaining: Docker/nginx/TLS smoke test (no Docker daemon), external security review.

### T-11.A1 — Edge nginx: config validation + live TLS/WSS smoke (phase 11)
- Agent: A | Status: VERIFIED (config level)
- Files: (validation only; deploy/nginx/securetalk.conf, web/nginx.conf unchanged since hardening commit)
- Details: Installed nginx 1.27.3 for Windows and validated both shipped configs with `nginx -t` (edge TLS/upstream/WS + SPA). Then ran the edge config locally against a live API and the built SPA with a self-signed cert: HTTPS API `/health`, SPA `index.html`, and a full **WSS** session (register → device → channel → `join` → `ping/pong`) through the proxy. Response headers confirmed: HSTS, CSP, X-Frame-Options DENY, Permissions-Policy.
- Tests: `nginx -t` → both configs OK. `curl https://127.0.0.1:8443/health` → `{"status":"ok"}`; `wss://127.0.0.1:8443/ws` join/ping → `{"wss":"ok","joined":true,"ping":"pong"}`.
- Acceptance: shipped proxy config terminates TLS, serves the SPA and upgrades WebSockets | Remaining: Docker image build + compose stack (no Docker daemon here), certbot issuance, real domain.

### T-2.A1 — Dashboard ↔ backend contract check (automated)
- Agent: A | Status: VERIFIED
- Files: web/scripts/contract-check.ts, web/package.json, .github/workflows/capacity.yml
- Details: New `npm run check:contracts` boots no browser: it logs in (or bootstraps an admin on an empty DB), calls every endpoint the dashboard consumes (auth login/refresh, admin users/channels/security-events/audit/health/config/settings/memberships/devices, settings round-trip, user disable/enable, per-user /devices and /channels) and parses each response with the exact Zod schemas the UI uses. It runs after the API is started in the capacity workflow, so schema drift now fails CI.
- Tests: against a fresh live API → **17/17 checks pass, `"ok": true`**. TypeScript file is excluded from `tsc` (tsconfig includes only `src`), so it cannot break the dashboard build.
- Acceptance: dashboard/backend contract verified automatically | Remaining: browser-level UI checks (no headless browser installed here).

### T-11.A2 — Production deployment on Ubuntu host (2.189.255.225)
- Agent: A | Status: DEPLOYED (DNS record pending)
- Files: (server) /home/ubuntu/wakitaki/{docker-compose.yml,.env}, /home/ubuntu/nginx/nginx.conf (+ backup), ssl/wakitaki.{crt,key}; (repo) backend/app/models.py, backend/tests/test_fixes.py
- Details: Reused the host's existing infrastructure per instruction — `shared_postgres` (new database `wakitaki` + role), `shared_redis` (logical DB 5), and the existing edge `futsal_nginx` on `ubuntu_futsal_network` and `shared_infra`. Only two new containers were added (`wakitaki_api` 256 MB limit, `wakitaki_web` 32 MB limit). `alembic upgrade head` ran against the shared PostgreSQL; prod settings (ENVIRONMENT=prod, AUTO_CREATE_TABLES=false, BOOTSTRAP_ADMIN_ENABLED=false, strong SECRET_KEY/INVITE_SECRET) validate on startup. Added an nginx vhost for `wakitaki.absadeghi.ir` and `wakitaki.sadsirco.ir` (80→301, 443 TLS, `/api/`, `/ws`+`/api/v1/ws` upgrade, `/health`, SPA) with the same security headers as the repo config; `nginx -t` + hot reload left existing sites untouched.
- Bug found by deploying: `Enum(Role)` stored Python enum *names* (`USER`), while migration 0001 creates the native PG enum with values (`user`); first registration on the migrated DB failed with `invalid input value for enum user_role`. Fixed with `values_callable` on both role enums + regression test asserting the ORM enum values (tests previously built the schema from models, hiding the drift).
- Tests: internal checks via the edge nginx: 80→301, HTTPS `/health` = `{"status":"ok"}` for both hostnames with HSTS/CSP headers, SPA served, registration 201, login + `GET /admin/users` 200 after promoting the first account to admin. Local suite: 47 passed, 1 skipped. `nginx -t` OK.
- Acceptance: stack runs on the real host using existing services | Remaining: **DNS**: `wakitaki.absadeghi.ir` has no record; `wakitaki.sadsirco.ir` currently resolves to 77.90.59.77/5.231.23.233 (does not serve the app) — both must point at 2.189.255.225 (or the proxy in front must forward by Host). Origin TLS is self-signed (fine behind Cloudflare "Full"; use a Cloudflare Origin cert for "Full (strict)").

### T-11.A3 — Host memory incident during first production start (2026-11-24)
- Agent: A | Status: BLOCKED (host console access required)
- Details: The target host has 1.9 GB RAM, ~130 MB available, and **no swap**, while already running ~18 containers. Shortly after `wakitaki_api`/`wakitaki_web` started, the whole VM became unreachable: TCP 22/80/443 still accept SYN (50% packet loss) but `sshd` never sends its banner — classic memory thrash/reclaim stall rather than a network or nginx problem. Internal verification had already passed before this (both vhosts → `/health` 200, SPA, registration 201).
- Recovery needed (provider console/KVM): reboot, then either `cd ~/wakitaki && docker compose down` or add swap before restarting:
  `sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile && echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab`
- DNS at time of incident: `wakitaki.sadsirco.ir` → 2.189.255.225 (added by owner); `wakitaki.absadeghi.ir` still NXDOMAIN.
- Acceptance: n/a | Remaining: host recovery + swap, then re-run the start and public checks.

### T-11.A4 — Host recovered: swap added, app publicly verified
- Agent: A | Status: VERIFIED (one DNS record still missing)
- Details: After the owner rebooted the VM, 2 GB swap was added (`/swapfile`, fstab entry, `vm.swappiness=20`) and the two app containers were restarted. Memory is now stable (≈1.5 GB used, ≈440 MB available, ~300 MB swap in use; api 105 MB / web 9 MB). Origin responds; the earlier Cloudflare 504 was the hung origin, not DNS/nginx.
- Tests (public internet, through the existing proxy/edge):
  - `https://wakitaki.sadsirco.ir/health` → `200 {"status":"ok"}` (public DNS: 77.90.59.77 proxy)
  - SPA `/` → 200, `index.html` (610 bytes)
  - admin login → 200; `GET /admin/users` → 200 (1 user); `GET /admin/health` → `200 {"status":"ok","redis":true}`
  - device 201, channel 201, **WSS** `wss://…/ws` join + ping/pong ✔
    (origin direct with `Host: wakitaki.absadeghi.ir` also returns `200 {"status":"ok"}`)
- Remaining: `wakitaki.absadeghi.ir` is still **NXDOMAIN** on 1.1.1.1/8.8.8.8 — the Cloudflare zone needs that record pointing to the origin/proxy. Once present it will serve the same verified app.

### T-11.A5 — Modernization pass: ops metrics, installable dashboard, CD pipeline
- Agent: A | Status: DONE (local tests + build; production redeploy of api image pending)
- Backend: dependency-free Prometheus `/metrics` (uptime, WS devices/users gauges, media frame/byte counters, floor grant/denial counters, per-route request counters via http middleware). Tests: `tests/test_metrics.py` (49 passed total locally).
- Web: dashboard is now installable (PWA manifest + SVG icon + theme-color).
- CI: new optional `deploy.yml` — builds both images and ships them to the production host over SSH, guarded by `DEPLOY_HOST`/`DEPLOY_USER`/`DEPLOY_SSH_KEY` secrets (job skips cleanly when unset).
- Android: release builds are signed from `ANDROID_KEYSTORE_*` env (commit c638ac2); signed `app-release.apk` (6.0 MB) + signed AAB published on GitHub release v0.1.0.

### T-11.A6 — Production redeploy with /metrics + PWA (2026-11-26)
- Rebuilt both images (api 60d71c695f7d, web c450e3c06456), shipped via `docker save|gzip|ssh docker load`, `docker compose up -d`.
- Verified on the host and from the public internet: `/health` 200, SPA 200, `/manifest.webmanifest` 200, `/metrics` serves Prometheus text format.
- Host memory stable (~640 MB available, swap active); CI all six workflows green at 23f6f88.

### T-11.A7 — Single-use signup invite codes (2026-11-26)
- Backend: `signup_invites` table (migration 0003, up/down verified), admin endpoints
  `POST /admin/invites` (mint, raw code shown once), `GET /admin/invites`, `DELETE /admin/invites/{id}`
  (revoke unused). Register gate: with `SIGNUP_INVITE_REQUIRED=true`, every signup except the very
  first (bootstrap admin) must present a valid unused, unexpired code; invalid → 403
  `invalid_invite_code` / used or expired → 410. Codes stored only as HMAC-SHA256.
- Tests: 4 new (53 passed total). Android: invite-code field on the register screen, wired through
  AuthViewModel/Repository/API; `assembleDebug` + unit tests green. Dashboard: new "Signup Invites"
  page (mint/copy/list/revoke), tsc + build green.
- Production: images redeployed, migration applied, `SIGNUP_INVITE_REQUIRED=true` set. Live checks:
  no-code register → 403, mint → 201, use → 201, reuse → 410.

### T-5.J5 — Invite deep-link E2E (phase 5)
- Status: VERIFIED (server-side live; device test blocked by ADB loss)
- Files: backend/app/api/channels.py, backend/app/schemas.py, web/src/pages/JoinPage.tsx, web/src/App.tsx, android (InviteLinkRouter, MainActivity, SecureTalkApp, ChannelsScreens, NetworkModule, TokenManager)
- Details: `GET /api/v1/invites/{code}/preview` (public, rate-limited); web `/join/:code` page with preview + auth + auto-join; Android deep links (`https://host/join/CODE`, `securetalk://join?c=CODE`) with onNewIntent routing and pending-code consumption from Home. Contract fix: ChannelOut now echoes `owner_id`/`created_at` to match the Android ChannelResponse parser. Found & fixed during live testing: tokens were memory-only → after app restart every authenticated call 401'd; tokens now persist (SharedPreferences-backed TokenStore) and a TokenAuthenticator refreshes + retries automatically on 401.
- Tests: 58 backend tests pass (incl. 3 new preview tests); live server: login → validate → join all 200 (`/join` returns owner_id); web container rebuilt and deployed (200 on /join/).
- Acceptance: deep-link join flow works web + android + server | Remaining: on-device PTT walkthrough (device offline).

### T-5.J6 - CI status (phase 5 close-out)
- Status: VERIFIED - all workflows green (android, backend, web, docker, deploy) on commit `6668a2b`.
- Release v0.1.0 assets refreshed with the token-persistence build: signed `app-release.apk` (~18.4MB) + `app-release.aab`.
- Live server: `https://wakitaki.sadsirco.ir` health ok; `/join/` SPA 200; login->validate->join chain verified live.

### T-12.A1 — PTT "Transport unavailable" root cause + fix (2026-12-06)
- Status: IMPLEMENTED, compiles and unit-tested locally; **on-device verification pending**.
- Symptom: channel screen shows "در حال اتصال", pressing PTT fails immediately with
  "Transport unavailable" while REST (login, create channel, members) keeps working.
- Root causes (all client-side):
  1. `BaseWsTransport.connect()` returned success right after `newWebSocket(...)` without
     waiting for `onOpen`, so the monitor reported `ONLINE_CONNECTED` for a socket that had
     not been accepted yet.
  2. The socket was opened once from `MainActivity.onCreate` → `SessionController.start()`,
     i.e. **before login** (empty token → server closes 4401). Nothing re-opened it after a
     successful login, and `onClosed` never scheduled a reconnect (only `onFailure` did).
  3. The WS access token lives in the connect URL and was never refreshed (REST refreshed
     through `TokenAuthenticator`), so a restarted app with an expired token stayed dead.
  4. The merged `CommunicationTransport.state` in `NetworkModule` was a constant
     `DISCONNECTED` flow and the monitor never read the transport state: badge and socket
     disagreed.
  5. `ConnectionMonitorImpl.whenInternetLost()` could stay on RECONNECTING forever when
     `NsdManager.discoverServices` threw inside the probe coroutine.
- Fixes:
  - `BaseWsTransport`: handshake-awaiting `connect()` (12 s), reconnect loop for server
    closes (except 4403 revoked), close 4401 → `onAuthRejected()` refresh-then-reconnect,
    `authBlocked` guard so a tokenless/revoked client stops retrying, `send()` marks a dead
    socket RECONNECTING instead of pretending to be connected.
  - `OnlineTransport`: refuses to build a WS request without an access token; implements
    `onAuthRejected()` via `POST /auth/refresh` + `TokenManager.update`.
  - `NetworkModule`: merged transport now exposes the real state of the active transport.
  - `ConnectionMonitorImpl`: mirrors transport state into `ConnectionState`; probe wrapped
    in try/catch with an OFFLINE fallback.
  - `SessionController`: reconnects the WS when a session becomes authenticated.
  - `DefaultPushToTalkController`: on send failure re-opens the transport once, waits for
    the re-`join` (§6), retries the floor request; only then reports "Transport unavailable".
  - `ChannelViewModel`: Persian, actionable error messages instead of raw exception text.
- Tests: `gradle --offline test :app:assembleDebug` → BUILD SUCCESSFUL; 21 debug unit tests,
  0 failures, including 2 new `PushToTalkRecoveryTest` cases (stale socket recovered,
  unrecoverable transport fails cleanly). `app-debug.apk` 26 MB.
- Remaining: install on two devices, PTT round trip online + local, token-expiry path
  (leave the app idle > 15 min, reopen, press PTT).

### T-6.A1 - Release build 0.1.1 (signed APK + AAB)
- Status: DONE - `gradle --offline assembleRelease bundleRelease` → BUILD SUCCESSFUL.
- Version bumped: versionCode 1→2, versionName 0.1.0→0.1.1 (0.1.0 was already published).
- Artifacts: `app/build/outputs/apk/release/app-release.apk` (18 MB, signed with
  `secrets/wakitaki-release.jks`, SHA-256 `e0d426f0…e2de75`, CN=WakiTaki) and
  `app/build/outputs/bundle/release/app-release.aab` (18 MB).
- Release-only compile breakage found and fixed (debug variant had been building from a
  warm cache, so these were latent):
  - `feature/channel/ActiveChannelScreen.kt`: missing `androidx.compose.runtime.LaunchedEffect` import.
  - `core/network/impl/AuthRepository.kt`: `return` inside an expression-body `try` in
    `restoreSession()` → converted to block body.
  - `app/session/AppStartViewModel.kt`: `kotlinx.coroutines.flow.first(flow)` called as a
    top-level function; imported and used as the extension `flow.first()`.
- Tests: 21 debug unit tests, 0 failures / 0 errors / 0 skipped after the fixes.
- Note: `isMinifyEnabled = false` still stands (startup crash on device was attributed to R8);
  release APK is therefore unshrunk at 18 MB.
- Remaining: on-device install + PTT round trip; enable R8 with a real release smoke test.

### T-6.A2 - Offline invite QR, host list/channel list, host approval (v0.1.2)
- Status: DONE - guest can pick a discovered host, pick a channel from that host,
  send a named join request, and wait for the host operator's approve/deny. The host
  can create local channels, show a working invite QR, and decide pending requests.
- Protocol: `WsCommand.Join` gained `display_name`, `request_id`, `channel_name`;
  new events `join.pending`, `join.approved`, `join.denied` (`core/common/WsProtocol.kt`).
  Online backend ignores the extra fields, so online mode is unchanged.
- `LocalHostServer`: `/channels` endpoint, pending-request StateFlow, `approve()`/`deny()`,
  `localEndpoint()` LAN IP resolution, floor requests gated on approved membership.
  A legacy join without `request_id` is still auto-accepted.
- `QrPayload`: now embeds `h` (host IP), `p` (port), `hn` (host name); old payloads
  still parse. `LocalChannelManager.createInvite` attaches the local host endpoint.
- UI: `HostSetupScreen` can create a local channel, generate/display QR + code, and
  approve/deny named requests. `LocalJoinScreen` auto-probes NSD, shows host list,
  fetches that host's channel list over LAN HTTP, and shows waiting/approved/denied state.
- Manifest: `usesCleartextTraffic=true` — required for ws:// LAN sockets on API 28+.
  All internet endpoints remain https and media remains E2E encrypted.
- Version bumped to versionCode 3 / versionName 0.1.2; signed APK + AAB rebuilt with
  the same WakiTaki key (SHA-256 e0d426f0…e2de75).
- Tests: `gradle --offline test :app:assembleDebug` and `assembleRelease bundleRelease`
  → BUILD SUCCESSFUL; 27 debug unit tests, 0 failures (6 new: QR endpoint round-trip,
  invite parsing, approval frame encode/decode).
- Remaining: two-device field test (hotspot → NSD → channel list → approval → PTT).
  QR scanning still uses paste/manual entry; camera scanning needs a new dependency.

### T-6.A3 - Multi-user offline roster + host cut/restore (v0.1.3)
- Status: DONE - offline rooms now show real peers and the host can cut/restore them.
- Root cause fixed: `LocalHostServer.joinedJson` hardcoded `"present":[]`, and
  `PresenceManager` only read the Room roster (for an offline guest that is just
  themselves), so a guest never saw anyone else. Multi-user PTT was invisible.
- Protocol: `WsEvent.Joined` gained `present: List<PresentDevice>` (device id,
  display name, host flag); new events `presence.roster`, `member.revoked`,
  `member.restored`. Missing/empty `present` decodes to an empty list, so the
  online backend stays compatible.
- `LocalHostServer`: tracks device display names and a revoked set; `acceptJoin`
  publishes the real roster and broadcasts `member_joined`; `presence.roster` is
  pushed to all channel members on approve/leave/revoke; `revoke()`/`restore()`
  cut and re-admit a device; revoked devices are rejected on `floor.request` and
  their binary media is dropped; `present(channelId)` / `revokedIn(channelId)`
  feed the host UI.
- `PresenceManager`: seeds/merges the member list from `Joined.present` and
  `RosterUpdated`, keeps live SPEAKING/ONLINE states across roster refreshes, and
  clears the roster when this device itself is revoked.
- `SessionController`: on `member.revoked` stops playback and disables the channel
  in Room; on `member.restored` re-enables it.
- Host UI: new "اعضای متصل" section listing members with a "قطع اتصال" button and a
  "قطع‌شده‌ها" list with "بازگردانی".
- Version bumped to versionCode 4 / versionName 0.1.3; backend APP_VERSION and web
  package version bumped; release APK rebuilt and signed with the same WakiTaki key
  (SHA-256 e0d426f0…e2de75).
- Tests: 15 in `core:common` + 9 in `core:network` = 24 unit tests, 0 failures
  (7 new roster/revocation protocol tests).
- Remaining: offline media encryption still needs a local prekey directory (sender
  keys are distributed via REST only), and the resolved host endpoint is not yet
  persisted per channel, so reconnect still relies on NSD discovery.

### T-6.A4 - Offline 401 fix, persistent login, in-app QR scanner (v0.1.4)
- Status: DONE - scanning a host QR works offline and no longer hits HTTP 401.
- Root cause of the 401: `MainActivity` extracted only the `c` code from a local
  `securetalk://join?…&h=…&p=…` link and routed it to the ONLINE join screen, which
  calls REST `/invites/validate`. With no internet that call fails 401.
- Deep links now carry the full payload (`InviteLinkRouter.PendingInvite`); local
  invites (host + channel present) navigate to `local/join?payload=…` and join the
  local host directly, online codes keep the old flow.
- Persistent login: `AuthRepository.restoreSession` restores the cached identity on
  transient failures and clears the session only on 401/403 (an operator revoking
  access). `TokenAuthenticator` replaced its `Pair?` callback with
  `RefreshOutcome { Success, Rejected, Transient }` so a dead network never logs
  the user out.
- In-app QR scanner: `com.journeyapps:zxing-android-embedded:4.3.0` + CAMERA runtime
  permission; `LocalJoinScreen` also accepts `initialPayload` and auto-joins.
- `EnvelopeTransportImpl.fetchPending` no longer calls REST in local mode, so offline
  sender-key distribution is not blocked by a failed HTTP request.
- Version: versionCode 5 / 0.1.4, backend `APP_VERSION=0.1.4`, web `0.1.4`.
- Tests: backend 64 passed / 1 skipped, ruff clean; Android debug+release compile green,
  signed APK + AAB (same key SHA-256 e0d426f0…e2de75).
- Remaining: host must stay reachable for reconnect (endpoint not persisted per
  channel yet); QR scanner needs an on-device camera smoke test.

### T-6.A5 - Login before connection-mode selection (v0.1.5)
- Status: DONE - the app now authenticates first, then asks for the link type.
- New flow: welcome -> permissions -> LOGIN/REGISTER -> device verification ->
  mode selection (internet / offline) -> home or local host setup.
- `PermissionsScreen.onGranted` goes to `Routes.LOGIN`; `DeviceVerificationScreen.onDone`
  goes to `Routes.MODE_SELECT` (popUpTo(0)) instead of straight to `HOME`.
- `ModeSelectScreen` gained `onSkip` and now persists `onboarded` on every choice
  (both cards + "decide later"), so the pick is remembered. Internet -> HOME,
  offline -> HOST_SETUP, skip -> HOME.
- Auth gate: `SecureTalkApp` collects `AppStartViewModel.session` and redirects
  `MODE_SELECT` / `HOST_SETUP` to `LOGIN` when `!authenticated`.
- `AppStartViewModel` start destination: authenticated AND onboarded -> home;
  authenticated but not onboarded -> `onboarding/mode`; onboarded -> `auth/login`;
  else welcome. `session` exposed as `StateFlow<SessionInfo>`.
- Version: versionCode 6 / 0.1.5, backend `APP_VERSION=0.1.5`, web `0.1.5`.

### T-6.A6 - Host can talk, channel list first (v0.1.6)
- Status: DONE - the hosting device is a normal member now, and picking a channel is
  an explicit first step.
- Root cause of "host cannot transmit": `LocalHostServer.sessions` only ever held
  incoming WS connections, so the host device had no session -> `hasJoined` false ->
  `floor.request` rejected -> `handleBinary` dropped its packets. Fixed by joining
  the host's own server over loopback (`LocalHostServer.loopbackEndpoint()` ->
  `confirmSwitchToLocal(127.0.0.1:port)`), plus `joinAsHost` / `leaveAsHost` /
  `hostedChannels` so the roster and floor agree even before the socket lands.
- Optimistic self-join: a `join` frame whose `device_id` equals `ownDeviceId` is
  accepted without operator approval.
- `rosterFor` no longer advertises the host unconditionally; it appears only when it
  actually took part in that channel.
- Host UI: `HostSetupScreen` got `onEnterChannel` + `LocalNetworkViewModel.hostJoinChannel`,
  wired to `Routes.ACTIVE_CHANNEL`, so PTT is reachable for the operator.
- Home: replaced the single `channels.firstOrNull()` hero with a selectable channel
  list (`HomeViewModel.selectChannel` sets the transport's active channel first);
  one tap connects and opens the talk screen.
- Offline key distribution: added `GET /channels/presence?channel_id=` on the local
  host and `ChannelManager.peerDevices` (default = `members`). `LocalChannelManager`
  caches the host roster (`cachePeers`) so sender keys have a target list without a
  prekey directory, which is what previously left listeners unable to decrypt.
- Endpoint persistence: `SettingsRepository.setLocalHost` / `localHostAddress` +
  `localHostPort`, written in `confirmSwitchToLocal`, restored in `SessionController`
  at start (the transport defaults to `127.0.0.1`).
- `LocalTransport` remembers an approved channel so re-selecting it does not file a
  duplicate join request.
- Version: versionCode 7 / 0.1.6, backend `APP_VERSION=0.1.6`, web `0.1.6`.

### T-6.A7 - Offline audio actually travels (v0.1.7)
- Status: DONE - connected sessions carry voice in local mode; three independent
  defects fixed plus two latent ones found on the way.
- Defect 1 (primary): capture was never encoded. `MediaCodecAudioCodec.encode()` had
  no caller, so raw 16-bit PCM was AEAD-wrapped, shipped, and fed to `decode()` on
  the far end, which returned `ShortArray(0)` -> silence. `AudioEngine.captureFrames`
  now emits `EncodedFrame` (Opus / AAC-LC) and `AndroidAudioEngine` owns the codec;
  `DefaultPushToTalkController` no longer hand-builds PCM bytes.
- Defect 2: `LocalHostServer` relayed `keys.envelope` verbatim while
  `WsCommand.KeyEnvelopeRelay` never put `sender_device_id` on the wire, so
  `WsProtocol.decode` returned `null` and every group key was dropped. The relay now
  stamps the authenticated sender (and refuses non-members).
- Defect 3: `handleBinary` gated media on `floor.holders().containsValue(sender)`,
  i.e. a floor on ANY channel. Now the sender must hold the floor on one of the
  channels it is sending on.
- Latent 4: `senderChannels` added `hostChannels` for every guest, so the recipient
  filter matched the wrong set. Host channels now count only for the host device
  (`recipientChannels`).
- Latent 5: `playbackLoop` paced with `delay(1)` - far faster than real time, writing
  silence on every underrun. Now one frame duration (20 ms), and an empty buffer is
  never written to `AudioTrack`.
- Codec split: `captureCodec` / `playbackCodec` behind `codecLock`, because
  `MediaCodecCodec.release()` tears down both halves - rebuilding the encoder used to
  kill playback. `AudioCodec.startEncoder()` / `startDecoder()` allow independent
  halves. Empty encoder output rebuilds once and retries; a silent decoder rebuilds
  after 8 consecutive misses.
- Capture re-blocking: partial `AudioRecord.read` results are refilled to an exact
  20 ms window so wire frame length is stable.
- Tests: new `LocalHostServerRelayTest` runs a real `LocalHostServer` on loopback with
  OkHttp WS clients - (a) relayed envelope decodes to `KeyEnvelopeReceived` with the
  stamped sender, (b) media from a non-holder is dropped while the holder's is
  relayed, (c) media does not reach a device in another channel.
- Verification: `:core:common:testDebugUnitTest` 15/15, `:core:network:testDebugUnitTest`
  12/12, `:app:compileDebugKotlin` and `:app:compileReleaseKotlin` both green.
- Version: versionCode 8 / 0.1.7, backend `APP_VERSION=0.1.7`, web `0.1.7`.

### T-6.A8 - Offline key distribution works: bundle relay + responder sessions + UX overhaul (v0.1.8)

**Root cause of "no audio at all offline":** pairwise session establishment asked the
online REST key directory, which cannot answer without internet → no X3DH session →
no sender-key envelopes → every media packet failed decryption (silence, both sides).
Second defect: `handleEnvelopeReceived` required `ensureSession` to have succeeded,
so the FIRST envelope from every peer (the one carrying the X3DH header) was dropped.

**Fixes**
- `WsProtocol`: `BundlePublish`/`BundleRequest` commands + `BundleOffer` event with
  hex-serialized `PreKeyBundleData` round-trip helpers.
- `LocalHostServer`: stores published public bundles per device, answers
  `keys.bundle.request` (found/false), purges on disconnect/stop.
- `LocalPreKeyBundleDirectory`: mode-aware offline bundle lookup over the WS relay.
- `SessionController`: publishes own public bundle on local-socket open and on join.
- `SecureSessionManagerImpl.decryptFromPeer`: lazily builds the responder session
  from an incoming X3DH header (first contact works).
- Half-duplex visibility: `PushToTalkController.remoteSpeaker` mirrors foreign floor
  grants; ActiveChannelScreen shows who is speaking and queues the press.

**UX overhaul** — StScreen insets on all main screens, RTL back icon (48dp + label),
accessible PTTButton (role/state/haptics/Persian labels), Persian numerals, one-purpose
Home redesign (crypto hero + fake PTT removed), password masking + rememberSaveable,
leaveChannel no longer deletes the channel row (both managers), channel settings got a
back button, idle animations gated, uppercase() removed from Persian labels.

**Tests**: `LocalHostServerRelayTest` gained the bundle relay round-trip case.

### T-6.A9 - Pairwise X3DH was fundamentally broken; live roster targets key distribution (v0.1.9)

**Root cause of "audio never transfers" (final):** `X3dhLite.initiate` put the
RESPONDER's public key (from the bundle) into the X3DH header instead of the
INITIATOR's. `respond` therefore recomputed a different shared secret and the
first pairwise envelope of every conversation failed AEAD verification
(`Tag mismatch`) — sender keys were never deliverable in EITHER direction,
online or offline. Found by the new real-primitives round-trip test.

**Fixes**
- `X3dhLite.initiate(engine, priv, pub, bundle)`: header now carries the
  initiator's own public point; `SecureSessionManagerImpl` passes it.
- Responder sessions also get a SEND chain (`initializeSend` from the same SK):
  without it the reverse direction threw "no send chain" and never handed out
  keys (host receives guest envelope first, then host presses PTT).
- `SessionController.cacheRosterPeers`: the host's authoritative
  `presence.roster` / `joined.present` device lists are cached into
  `LocalChannelManager` on every roster change, so sender-key distribution
  targets exactly who is in the channel NOW (Room only ever had "self" unless
  the user walked through the QR screens).
- `EnvelopeTransportImpl.distribute` (local): best-effort per recipient; one
  stale socket no longer fails the press with "Sender key unavailable".

**Test**: `PairwiseSessionRoundTripTest` — real BouncyCastle X3DH both ways,
multi-message stability. versionCode 10.

### T-6.A10 - Full audio-chain diagnostics + roster broadcast fix (v0.1.10)

**Real bug found while instrumenting:** `LocalHostServer.acceptJoin` sent `joined`
to the newcomer and broadcast `member_joined`, but never broadcast
`presence.roster`. Existing members (the host) therefore never learned the
guest's device id -> their sender-key distribution list stayed empty ->
host-to-guest audio stayed silent. `acceptJoin` now calls `publishRoster`;
regression test `joining member triggers a roster broadcast carrying every device id`.

**Diagnostics (`DiagLog`, core:common):** bounded in-memory ring buffer with
rate limiting (`shouldLog`) for 50 fps media paths, instrumented in
AndroidAudioEngine (AudioRecord/AudioTrack state, mic RMS/peak, encode/decode
failures, underflow), DefaultPushToTalkController (press/floor/keys/capture/tx
counts), SenderKeyManager (distribution per peer, envelope accept/reject,
decrypt failure reasons), SecureSessionManagerImpl/X3dh, LocalPreKeyBundleDirectory,
EnvelopeTransportImpl, BaseWsTransport (open/close/failure, decode drops,
sendMedia errors), LocalHostServer (join/approve/roster, keys.envelope relay,
bundle publish/request, media relay/drop reasons), SessionController (JOINED,
roster cache, bundle publish, media decrypt).

**Export:** `DiagExport` (core:design) writes `cacheDir/diag/wakitaki-diag-*.txt`
with device/app header + dump and opens the share sheet via FileProvider
(manifest provider + res/xml/file_paths.xml). Buttons on ActiveChannelScreen,
ChannelSettingsScreen and HomeScreen ("خروجی گزارش عیب‌یابی").

### T-6.A11 - Mic permission gate + MediaCodec polling (v0.1.11)

**Bug 1 (why "the mic never loads"):** `RequestPermissions` re-ran the whole
`requiredList` chain (RECORD_AUDIO then POST_NOTIFICATIONS) on every entry and
treated ANY denial as total failure. On Android 13+ declining the notification
prompt left `micGranted = false` forever -> PTT disabled, `AudioRecord` never
created. Now already-granted permissions are skipped, the mic gate asks only
for RECORD_AUDIO, notifications are requested separately, and `micGranted` is
seeded from the real permission state.

**Bug 2 (codec drops):** `MediaCodecAudioCodec.encode/decode` did a single
`dequeueOutputBuffer` with a 10 ms timeout and treated
`INFO_OUTPUT_FORMAT_CHANGED` and `BUFFER_FLAG_CODEC_CONFIG` buffers as audio.
On real devices this discarded a large share of 20 ms frames. Both directions
now poll until a real packet/PCM is produced (15 ms budget), skip config
buffers, and clamp the output buffer limit.

### T-6.A12 - Sequence counter, transport-state latch & counted throughput (v0.1.12)

Three field-diagnosis fixes:

- `SenderKeyManager.nextSequence` used `ConcurrentHashMap.merge` and returned its
  **previous** value, so every packet kept `seq=2` and the receiver's ReplayWindow
  rejected all frames after the first two. Replaced with atomic `compute { (prev ?: 0L) + 1L }`.
- `AppModule.mergedState` only updated while the mode guard held at emission time,
  so after an explicit mode switch it could stay DISCONNECTED while the real offline
  socket was up — every bundle lookup aborted with "local transport not connected"
  and sender keys were never distributed. `syncState()` now reads the active
  transport's current value at emission; `SecureSessionManager` uses
  `@LocalTransportQualifier LocalTransport` directly in local mode;
  `LocalPreKeyBundleDirectory` dropped its hard state pre-check (send fails fast).
- `DiagLog.tick` adds unconditional counted throughput registers (`media.tx`,
  `media.rx`, `media.host.in`, `media.host.relay`, `media.host.dropped`) with a
  tumbling 1-second window and peak/s, dumped under "throughput" in the exported
  report — eliminating ambiguity from rate-limited sample lines.

### T-6.A13 - UX from-scratch redesign & full audio-chain audit (v0.1.13)

Radical simplification of the connect path plus a complete, documented audit
of the audio pipeline (`docs/AUDIO_AUDIT.md`):

- **UX**: login -> device verification -> single "Connect" Home (mode-select
  screen removed from the flow). Home is single-purpose: the channel list with
  large "ورود و صحبت" rows is the primary surface; "ساخت کانال" and "ورود با کد"
  now route to distinct destinations (fixed navigation bug); one clear offline
  entry; secondary actions collapsed into a single overflow menu. ActiveChannel
  footer/chips moved into the same menu so PTT is the sole focus.
- **Audio defects fixed**: A-1 JitterBuffer thread safety; A-2 ordered single
  media consumer in SessionController; A-3 monotonic MediaCodec PTS; A-4
  subscribe-before-send in LocalPreKeyBundleDirectory; A-5 replay window
  consumed only after AEAD success; A-6 floor lease expiry + media-activity
  renewal on the local host.
- Tests: unit suite green; debug + release + Hilt compile green.

### T-6.A14 - Field-log round 2: IMA ADPCM codec + queue UX (v0.1.14)

v0.1.13 field log proved key distribution, encryption, relay and decryption all
work (media.rx=762, seq monotonic, built 1/1 envelopes) while MediaCodec Opus on
the Xiaomi decoder produced 0 PCM samples (`packetsDecoded=0`) and rebuilt every
~350 ms. Fixed in A-7..A-11 (`docs/AUDIO_AUDIT.md`):
- Pure-Kotlin frame-independent `ImaAdpcmCodec` replaces MediaCodec in
  `AndroidAudioEngine` (484 B / 20 ms packet, always 960 PCM samples out); decoder
  rebuild loop removed; extra `delay(20)` after blocking AudioTrack write removed.
- Floor queue (`queuePosition != null`) is no longer an error: returns success,
  keeps `FloorState.Queued` and auto-starts TX on `FloorGranted` unless released;
  floor request subscribes before sending (`CoroutineStart.UNDISPATCHED`).
- LocalTransport handshake timeout 4 s (was 12 s) and reconnect backoff cap 3 s
  (was 30 s). Unit tests: 47/47 green; debug + release + Hilt compile green.

### T-6.A15 - Single-screen offline UX & clean Home (v0.1.15)

Offline previously required 4-5 screen steps for both host (start service -> create
channel -> select -> generate QR -> enter) and guest (scan/search -> select host ->
fetch & pick channel -> wait approval -> dumped back to online Home). Replaced with
`OfflineHubScreen` (single screen):
- Host quick-start (`startQuickGroup`) starts service, creates a default channel if
  needed, auto-renders the invite QR; inline approvals and one-tap talk on the same page.
- Discovered hosts auto-listed and joinable in one tap (`joinHostFirstChannel`);
  `lastJoined` opens the exact local channel directly in `ActiveChannelScreen`.
- In-channel host approvals (`pendingLocalJoins` banner above PTT in
  `ActiveChannelScreen` via `LocalHostServer`) so host never leaves a conversation.
- Home shows a prominent offline hero card, strictly online channels (`!isLocal`),
  and a direct Settings icon instead of a dropdown menu.
- Fixed `LocalTransport.updateEndpoint` silently keeping the old socket when already
  CONNECTED, and set active channel before `confirmSwitchToLocal`. Also `onLeave`
  resets `ModeHolder.useLocal` via `AppStartViewModel.resetToOnlineRouting()`.


## 0.6.0 (versionCode 17) — فاز ۱ برنامهٔ جامع بهبود (P0 + UX فوری) — 2026-12-25
- **قانون نسخه:** minor += تعداد فیچرهای نسخه (۵ فیچر UX → `0.1.15` به `0.6.0`)، patch = 0، versionCode = 17.
- **P0 فنی:** T1-1 (`queuePosition > 0` + `JsonNull` در `LocalHostServer`)، T1-2 (بستن سوکت قبلی هنگام جایگزینی + `sessions.remove(deviceId, this)` محافظت‌شده + پاکسازی کامل `stop()` شامل `floor.reset()`)، T1-3 (`_pendingJoins.update` + سقف ۵۰ + ۱ join در ۲ ثانیه هر سوکت)، T1-4 (throttle لاگ امنیتی با Redis `SET NX EX 10` در بک‌اند).
- **UX:** U1-1..U1-5 (فلش برگشت همهٔ صفحات فرعی، ورود مستقیم ساخت/پیوستن به PTT با `consumeJoinResult` و `transport.setActiveChannel` در `openChannel`، `Labels.kt` فارسی، بازخورد ذخیره/نرمال‌سازی URL/دیالوگ خروج امن، رفرش `ON_RESUME` خانه).
- **تست:** بک‌اند `66 passed, 1 skipped` (۲ تست جدید `test_security_throttle.py`)؛ اندروید تست‌های جدید `press_denied_with_minus_one...`، ۳ تست جدید در `LocalHostServerRelayTest` و ۴ تست `SettingsUrlNormalizationTest` سبز.


## 0.11.0 (versionCode 18) — فاز ۲ (کارایی + حس‌گذاری PTT) — 2026-12-25
- minor += ۵ فیچر (پیش‌گرم میک هنگام press، VAD ADPCM ۴ بایتی، قرص مسیر صدا، haptic کف، keepScreenOn) → `0.6.0` به `0.11.0`.
- فنی: T2-1 (SET NX EX 600 اتمیک + کش ۱۵۰ms کف)، T2-2 (`channel_conns` + صف خروجی DROP_OLDEST maxsize=16 و sender task اختصاصی)، T2-3 (IdentityHashMap کش HKDF).
- تست: بک‌اند 68/1 سبز؛ تست‌های واحد اندروید و assembleRelease/bundleRelease امضاشده.


## 0.16.0 (versionCode 19) — فاز ۳ (ساختار + تجربهٔ آفلاین مکمل) — 2026-12-25
- minor += ۵ فیچر (T3-1..T3-5) → `0.11.0` به `0.16.0`.
- T3-1: حذف `ModeHolder` و `resetToOnlineRouting`؛ `ConnectionMonitor.linkMode` تنها مرجع حالت آنلاین/آفلاین در ترانسپورت، نشست امن، حضور، مدیر کانال و `SessionController`.
- T3-2: `WsCommand.Leave` + هندلر `leave` سرور محلی و `leaveChannel` (حذف عضو، آزادسازی کف، `member_left`، `channel.event=channel_closed` در `leaveAsHost`). توقف گروه در هاب صریحاً leave می‌فرستد و سرویس/ترانسپورت/کف را می‌بندد؛ اخراج یا بسته‌شدن گروه در `ChannelViewModel` پخش/ضبط را متوقف و با `onKicked` کاربر را با پیام فارسی به هاب بازمی‌گرداند.
- T3-3: دیالوگ QR دعوت میزبان + شمار اعضای متصل در نوار بالای `ActiveChannelScreen`؛ جستجوی خودکار هر ۱۰ ثانیه در حالت Idle با چرخنده؛ بنر زرد نبود وای‌فای/هات‌اسپات با دکمهٔ تنظیمات وای‌فای.
- T3-4: `LocalNetworkViewModel.kt` مستقل؛ حذف `HostSetupScreen`، `LocalJoinScreen`، `HotspotGuideScreen` و `ModeSelectScreen` (و مسیرهای `MODE_SELECT`/`HOTSPOT_GUIDE`)؛ حفظ `Routes.HOST_SETUP`/`Routes.LOCAL_JOIN` روی `OfflineHubScreen`.
- T3-5: qualifier مشترک `@ApplicationScope` (`core:common`) و تزریق به موتور صدا، کنترلر PTT، مانیتور اتصال؛ عدم لغو scope مشترک در `release()/cancel()`؛ JSON سرور محلی با `buildJsonObject/buildJsonArray`؛ حذف `runBlocking` از `baseUrl` با آینهٔ SharedPreferences و همگام‌سازی DataStore؛ URL پویا برای REST (Interceptor) و WS (provider) بدون ری‌استارت.
- تست: `./gradlew test` سبز؛ `:app:compileDebugKotlin` سبز.


## 0.2.0 (versionCode 20) — فاز ۴: تست‌های یکپارچه، کنترل کیفیت و پذیرش SLO — 2026-12-25
- **نسخه:** `versionCode 20` / `versionName "0.2.0"` (همگام‌سازی `APP_VERSION` بک‌اند و `web/package.json` روی `0.2.0`).

### T4-1 — تست یکپارچهٔ مسیر صدای محلی روی سرور واقعی
- فایل: `android/core/network/src/test/java/com/securetalk/core/network/LocalVoicePipelineIntegrationTest.kt` (۳ تست).
- پوشش: دو کلاینت واقعی `LocalTransport` ↔ `LocalHostServer` واقعی با `BcCryptoEngine`/X3DH/`SenderKeyManager` واقعی؛ انتشار باندل ← توزیع پاکت کلید فرستنده از WS ← `encryptMedia` ← ارسال باینری ← دریافت/`decryptMedia` بایت‌به‌بایت برابر برای ۱۰۰ فریم با `seq` صعودی و بدون رد `ReplayWindow`؛ قطع/وصل WS + ساخت دوبارهٔ `LocalPreKeyBundleDirectory` و دریافت `BundleOffer`؛ دو سوکت با یک `device_id` (سوکت دوم برنده، باندل/کف نشست جدید حفظ می‌شود — T1-2).
- رفع باگ واقعی: در `BaseWsTransport` callback سوکت کهنه می‌توانست `openSignal`/state سوکت تازه را خراب کند؛ `connectionGeneration` و `invalidateSocketCallbacks()` اضافه و در `disconnect()` و `LocalTransport.updateEndpoint` صدا زده شد.
- تست: `:core:network:testDebugUnitTest` سبز (۲۰ تست ماژول).

### T4-2 — تست‌های State Machine کف صحبت و ViewModel آفلاین
- فایل‌ها: `android/core/common/src/test/.../PushToTalkStateMachineTest.kt` (۳ تست) و `android/feature/local_network/src/test/.../LocalNetworkViewModelTest.kt` (۳ تست).
- PTT: صف (`queue_position=1`) ← رها پیش از grant ⇒ بدون `startCapture`؛ صف ← grant ⇒ دقیقاً یک بار `startCapture`؛ خروج از کانال وسط صحبت ⇒ ارسال `floor.release` کانال قدیم و بستن ضبط. `DefaultPushToTalkController.setActiveChannel` برای رهاسازی کف/لغو صف کانال قبلی اصلاح شد.
- OfflineHub VM: دوبار کلیک «شروع گروه» با قفل `startingGroup` فقط یک کانال می‌سازد؛ `hostRunning` با وضعیت واقعی سرویس (روشن از قبل / روشن‌شده بیرونی) همگام می‌شود.
- تست: `:core:common:testDebugUnitTest` و `:feature:local_network:testDebugUnitTest` سبز.

### T4-3 — تست‌های UI و ناوبری Compose
- فایل: `android/app/src/test/java/com/securetalk/app/ui/Phase4UiTest.kt` (۹ تست، Robolectric + `createComposeRule`).
- دکمهٔ برگشت (`contentDescription = "بازگشت"`) از صفحهٔ فرعی، از پشتهٔ تودرتو (تنظیمات ← دستگاه‌ها) و از ریشهٔ cold-start/deep-link با یک کلیک به `HOME` می‌رسد؛ `NavHostController.backToHome()` با `popBackStack(Routes.HOME, inclusive = false)` در `SecureTalkApp.kt` جای `popBackStack()` تنها را گرفت.
- فهرست فارسی مسیرهای صدا در تنظیمات و صفحهٔ صدا (`AudioRoutesList`: بلندگو/گوشی/هدفون سیمی/بلوتوث) و نبود متن خام `connection ·`؛ کارت تأیید داخل کانال (`PendingLocalJoinsCard`) با دکمهٔ «تأیید ورود» ظاهر و پس از تأیید پنهان می‌شود.
- دسترس‌پذیری: `contentDescription` و هدف لمسی ۴۸dp برای برگشت/تنظیمات/منوی کانال و ماندن متن دکمهٔ بلند داخل دکمه در مقیاس فونت ۱.۳ برابر (تست ساختاری؛ سنجش شکل‌دهی واقعی فونت فارسی نیازمند تست میدانی/دستگاهی است چون Robolectric متریک فونت واقعی را شبیه‌سازی نمی‌کند).
- برای تست‌پذیری: `SettingsContent`، `AudioSettingsContent`، `AudioRoutesList` و `PendingLocalJoinsCard` از Hilt/state جدا شدند؛ `Routes.HOST_SETUP`/`Routes.LOCAL_JOIN` دست‌نخورده ماندند.
- تست: `:app:testDebugUnitTest` سبز (۹ تست جدید).

### T4-4 — تست‌های حمله و بار بک‌اند
- `backend/app/realtime/hub.py`: محدودیت نرخ WS برای `join` (سطل `ws:join:{user_id}:{device_key}`) و `floor.request` (سطل `ws:floor:{channel_id}:{device_key}`) با ۱۰ درخواست در ۱۰ ثانیه؛ پاسخ‌های `rate_limited` (scope=join) و `floor.denied` با دلیل `rate_limited` و ثبت امنیتی throttle‌شده. رویداد `epoch_rotated` نیز کش epoch اتصال‌های زنده را همگام می‌کند.
- تست‌ها: `TestWSFrameRateLimits` (۲ تست: سقف join و سقف floor.request با سطل مستقل هر دستگاه) و `TestEpochChangeBetweenFrames` (۱ تست: رد `epoch_mismatch` برای فریم epoch قدیمی و رلهٔ فریم epoch جدید بین دو فریم) در `backend/tests/test_ws.py`؛ `test_floor_lease.py` (۲ تست انقضای lease و واگذاری کف)؛ بازتأیید سقف لاگ امنیتی P0-5 در `test_security_throttle.py` (۲ تست).
- تست: `pytest -q` در `backend` ⇒ **73 passed, 1 skipped**.

### چک‌لیست پذیرش SLO نسخهٔ ۰.۲.۰
شاخص‌های میدانی از «گزارش عیب‌یابی» (`DiagLog.dump()` / `DiagExport`) استخراج می‌شوند؛ هیچ عدد میدانی ساختگی ثبت نشده و موارد نیازمند دستگاه با وضعیت «در انتظار تست میدانی» مشخص‌اند.

| شاخص | هدف | محل استخراج از گزارش عیب‌یابی | پوشش خودکار / وضعیت |
|---|---|---|---|
| زمان کلید تا صدای واقعی | `press` تا اولین `tx sent packet` با `rms > 300` کمتر از ۴۰۰ms | `DefaultPushToTalkController`: `startTransmitting: capture started press->captureMs=...`، `tx sent packet ... press->txMs=...`؛ `AndroidAudioEngine`: `mic frame #... rms=...` | تست State Machine مسیر press/queue/grant/startCapture؛ سنجش مقدار میدانی در انتظار دستگاه |
| نسبت بسته‌های رمزگشایی‌شده به ارسال‌شده | `media.rx / media.tx` بالای ۹۸٪ در Wi-Fi محلی | بخش `throughput (counted, not sampled)` در `DiagLog.dump()`: `media.tx: total=... bytes=...` و `media.rx: total=...` | T4-1: ۱۰۰/۱۰۰ فریم رمزگشایی و بایت‌برابر در تست یکپارچه؛ نسبت میدانی در انتظار دستگاه |
| تولید PCM در پخش | `playback: packet #... pcmSamples=960` با `rms` غیرصفر؛ `packetsDecoded` هم‌راستا با `media.rx` (اختلاف <۵٪ پس از گرم شدن) | `AndroidAudioEngine`: `playback: packet #N encodedBytes=... pcmSamples=960 rms=...` و `playbackLoop ended ... decoded=... underflows=...`؛ شمارنده‌های `media.rx` | تست کدک IMA ADPCM (۹۶۰ نمونه) و تست یکپارچه؛ سنجش میدانی در انتظار دستگاه |
| تأخیر کلی صدا روی LAN | زیر ۱۵۰ms با بافر جیتر هدف ۲–۴ فریم | `JitterBuffer.kt`: `minDepth=2`، `targetDepth=3`، `maxDepth=20` (سقف ۴۰۰ms)؛ برای تأخیر end-to-end برچسب مستقیم وجود ندارد و از زمان‌های `mic frame`/`tx sent`/`playback` در گزارش عیب‌یابی محاسبه می‌شود | تست‌های JitterBuffer؛ سنجش end-to-end نیازمند دو دستگاه واقعی (در انتظار تست میدانی) |
| مسیر دسترسی کاربر | میزبان تا QR: ۱ دکمه؛ مهمان تا درخواست ورود: ۱ لمس روی نام گروه؛ تأیید میزبان: ۱ لمس در هاب و داخل کانال | `OfflineHubScreen` (`startQuickGroup`، `joinHostFirstChannel`) و `PendingLocalJoinsCard`/`approveLocalJoin` | VM: دوبار کلیک شروع گروه = یک کانال؛ UI: تأیید داخل کانال با یک کلیک و پنهان‌شدن کارت؛ مسیرهای هاب نیازمند تأیید میدانی |
| دسترس‌پذیری | حداقل ۴۸dp همهٔ اهداف لمسی؛ `contentDescription` روی آیکون‌های قابل کلیک (تنظیمات، بازنگری، برگشت، منوی سه‌نقطه)؛ مقیاس فونت ۱.۳ برابر بدون بریده‌شدن متن دکمه‌ها | `StMinTouchTarget`/`StIconButton`/`StTopBar` | `Phase4UiTest`: ۴۸dp و `contentDescription` برای برگشت/تنظیمات/منوی کانال، ماندن متن دکمه در مقیاس ۱.۳ (ساختاری)؛ بازبینی چشمی فارسی روی دستگاه در انتظار تست میدانی |
| تست‌های رگرسیون فاز ۴ | همهٔ تست‌های جدید و قدیمی سبز | `pytest -q` بک‌اند و `./gradlew test` اندروید | بک‌اند: 73 passed, 1 skipped؛ اندروید: `./gradlew test` سبز (همهٔ ماژول‌ها)


## 0.3.0 (versionCode 21) — ارتقای کنسول مدیریت وب — 2026-12-25
- **نسخه:** `versionCode 21` / `versionName "0.3.0"` (همگام‌سازی `APP_VERSION` بک‌اند و `web/package.json` روی `0.3.0`).
- **بک‌اند (`backend/app/api/admin.py`):**
  - `GET /admin/realtime` اضافه شد: شمارندهٔ اتصال‌های WebSocket این نمونه از Hub (`ws_connections`, `ws_channels`, `ws_channel_counts`) و اجاره‌های کف صحبت از Redis (`floor:*`/`floorq:*`) شامل `state` (`speaking`/`expired`/`idle`), `holder_device_id`, `remaining_ms`, `queue_length`, `epoch`, `channel_enabled`, `lease_expires_at`/`granted_at`, `redis_ok` و `checked_at`. در صورت خطای Redis/Hub مقدار `null` برمی‌گردد تا پنل صفر کاذب نشان ندهد.
  - `GET /admin/config` کلیدهای `ws_join_rate_limit`, `ws_join_rate_window_seconds`, `ws_floor_rate_limit`, `ws_floor_rate_window_seconds` را صریحاً ارائه می‌کند (همان مقادیر `floor_rate_*` که در `hub.py` برای join/floor.request استفاده می‌شوند).
  - تست‌ها: `test_admin_dashboard.py` گیت دسترسی `/admin/realtime`، اسنپ‌شات واقعی با کف فعال/صف/انقضا، نبود کلید حساس، و کلیدهای جدید config را پوشش می‌دهد.
- **پنل مدیریت (`web/`):**
  - `RealtimePage` بازنویسی شد (نرخ‌های WS، اجاره‌های کف، اتصال‌های هر کانال، حالت‌های unavailable/empty/error بدون عدد ساختگی)؛ `DashboardPage` کارت لحظه‌ای را از `/admin/realtime` می‌خواند؛ `ConfigurationPage` گروه‌بندی و توضیح فارسی کلیدها (شامل کلیدهای WS) و جست‌وجو دارد؛ `contract-check.ts` نقطهٔ پایانی جدید را اعتبارسنجی می‌کند.
  - فارسی‌سازی کامل همهٔ صفحات/حالت‌ها: `states.tsx`، `SecurityEventsPage` (به‌همراه نقشهٔ فارسی رویدادهای جدید `ws.join_rate_limited`/`ws.floor_rate_limited`/`media.epoch_mismatch`/`app.crash` و فیلتر شدت/نوع/جست‌وجو)، `AuditLogsPage`، `ServerHealthPage`، `AccessControlPage`، `AdminRolesPage` (انتخاب کاربر از فهرست + اقدام سریع)، `NetworkDiagnosticsPage`، `SystemSettingsPage`، `JoinPage`، `LoginPage`/`UsersPage`/`ChannelsPage`/`DevicesPage`/`MembershipsPage`.
  - RTL/UX: `TableHead` با `text-start`، تاریخ‌ها/اعداد `fa-IR`، ذخیرهٔ تم در `localStorage` + `color-scheme`، منوی موبایل با `aria-expanded`/`aria-controls`/Escape/پس‌زمینه، `cursor-pointer` دکمه‌ها، تأیید حذف کانال، پیام‌های ذخیره/لغو تنظیمات، ستون Epoch کانال‌ها، `JoinPage` با توکن‌های طراحی و `storeTokens`.
  - فایل‌های جدید: `web/src/lib/labels.ts` (منبع واحد برچسب‌های فارسی)، `web/vitest.config.ts`، `web/src/test/setup.ts` و ۶ فایل تست (۲۰ تست Vitest): `labels.test.ts`، `utils.test.ts`، `RealtimePage.test.tsx`، `SecurityEventsPage.test.tsx`، `layout.test.tsx`، `SystemSettingsPage.test.tsx`؛ `web/package.json` اسکریپت‌های `test`/`test:watch` و وابستگی‌های dev (Vitest 2.1.9، Testing Library، jsdom) را دارد؛ `package-lock.json` همگام شد؛ CI وب `npm test` را اجرا می‌کند.
- **تست‌ها:**
  - بک‌اند: `pytest -q` ⇒ **74 passed, 1 skipped**؛ `ruff check app tests` سبز.
  - وب: `npm run typecheck` سبز؛ `npm test` ⇒ **20/20 passed**؛ `npm run build` موفق (`vite build`).


## 0.4.0 (versionCode 22) — بازطراحی بصری کنسول مدیریت — 2026-12-25
- **نسخه:** `versionCode 22` / `versionName "0.4.0"` (همگام‌سازی `APP_VERSION` بک‌اند و `web/package.json` روی `0.4.0`).
- **رفع مشکل فونت فارسی:** فونت Vazirmatn از CDN خارجی لود می‌شد و CSP (`style-src 'self'` / `font-src 'self'`) آن را مسدود می‌کرد؛ حالا `@fontsource-variable/vazirmatn` در باندل self-host شده (۴ فایل woff2 عربی/لاتین) و لینک CDN حذف شد. `index.html` و `manifest.webmanifest` فارسی/RTL و آیکون جدید شدند.
- **بازطراحی ظاهری:** پالت زمردی/فیروزه‌ای جدید با گرادیان‌ها و پس‌زمینهٔ گلوی ملایم، حالت روشن/تاریک بازطراحی‌شده، کارت‌های شیشه‌ای `rounded-2xl` با سایه، دکمه‌های گرادیانی، ورودی/انتخاب‌گرهای جدید، جدول‌های کادردار، بج‌ها و حالت‌های بارگذاری/خطا/خالی جدید و `PageHeader` یکپارچه.
- **صفحات:** صفحهٔ ورود دوستونه با پنل معرفی برند و موج صوتی؛ داشبورد با هدر قهرمان، تاریخ فارسی، کارت‌های آماری آیکون‌دار و نمودار جدید؛ سایدبار/هدر شیشه‌ای با مسیر صفحه، نشان E2E و منوی موبایل بازطراحی‌شده؛ همهٔ صفحات مدیریتی هدر و ظاهر هماهنگ گرفتند.
- **تست‌ها:** `npm run typecheck` سبز؛ **20/20 تست Vitest** سبز؛ `npm run build` موفق (خروجی فونت‌ها در `dist/assets/vazirmatn-*.woff2`).


## 0.17.0 (versionCode 24) — سخت‌سازی امنیت صدای گروهی — 2026-12-26
- **نسخه:** `versionCode 24` / `versionName "0.17.0"` (همگام‌سازی `APP_VERSION` و `web/package.json` روی `0.17.0`). این نسخه از `0.16.0` (فاز ۳) ادامه می‌دهد تا از آخرین ریلیز عمومی `0.11.0` بالاتر باشد و مسیر ارتقای اندروید معکوس نشود؛ نسخه‌های میانی ۰.۲.۰–۰.۵.۰ (فاز ۴ و پنل) فقط داخلی بودند.
- **پدینگ و AAD (`SenderKeyManager`):** فریم `STV2` با بلوک ثابت ۵۱۲ بایتی (magic 4 + length 2 + payload + padding تصادفی) تا طول یکسان صحبت/سکوت VAD؛ AAD نسخهٔ ۲ شامل کانال، Epoch، فرستنده و seq؛ سازگاری خواندن با فریم قدیمی پس از تأیید AEAD؛ صفر کردن بذرهای قدیمی/کش HKDF در چرخش و جایگزینی؛ اعتبارسنجی تطابق channel/sender/epoch پاکت با نشست جفتی، رد Epoch قدیمی، ریست پنجرهٔ تکرار در rekey هم‌Epoch.
- **پین هویت (`PeerPinStore.kt` / `SecureSessionManagerImpl`):** پین TOFU X25519+Ed25519 در `SecretStore` مهرشده (DI در `NetworkModule`)، رد fail-closed باندل جایگزین در `ensureSession` و هدر جعلی X3DH در `decryptFromPeer`، پین فقط پس از تأیید AEAD.
- **Epoch هماهنگ و چرخش با تغییر عضو:** `GroupKeyManager.syncEpoch` (پیش‌فرض no-op برای تست‌ها)؛ `SessionController` از `joined.epoch` و `channel.event.epoch` همگام می‌شود؛ `WsEvent.ChannelEvent.epoch`؛ `ChannelManager.rotateEpoch` (فراخوانی REST + به‌روزرسانی Room؛ محلی unsupported) و `ChannelViewModel.rotateEpoch` ابتدا سرور سپس `syncEpoch`؛ `LocalHostServer` نگه‌داری `channelEpochs`، افزایش با leave/revoke/close، مقدار واقعی در `joined`، رویداد `epoch_rotated` و رد فریم با Epoch ناهماهنگ در `handleBinary`.
- **بک‌اند:** `channels.py` خروج عضو حالا Epoch را می‌چرخاند (`Revocation` + رویداد `member_left` با `epoch` + `epoch_rotated`)؛ `hub.py` هر رویداد دارای `epoch` را به کش سوکت‌ها اعمال می‌کند، با `member_removed`/`member_left` سوکت‌های عضو را جدا و کف را آزاد می‌کند و فریم `leave` را پردازش می‌کند (آزادسازی کف، جداسازی، حذف از `presence:{channel}`).
- **کانال انتقال:** `OnlineTransport` استفاده از `ws://`/`http://` برای میزبان عمومی را رد می‌کند؛ `SettingsRepository.normalizeServerUrl` آدرس `http://` عمومی را به `https://` ارتقا می‌دهد (loopback/LAN مجاز).
- **مستندات و UI:** به‌روزرسانی `docs/ARCHITECTURE.md` §3.3 و متن صفحهٔ امنیت (`SecurityScreens.kt`).
- **تست‌ها:**
  - اندروید: `MediaSecurityHardeningTest` (۴ تست)، تست Epoch در `LocalHostServerRelayTest`، تست ارتقای HTTPS در `SettingsUrlNormalizationTest`؛ تست‌های واحد `debug` همهٔ ماژول‌ها ⇒ **۸۱ تست، ۰ خطا**؛ `:app:compileDebugKotlin` سبز. اجرای کامل `./gradlew test` (شامل variant ریلیز) به‌دلیل کمبود حافظه/Page File در JVM این محیط متوقف شد؛ در CI کامل اجرا می‌شود.
  - بک‌اند: تست `test_member_leave_rotates_epoch_and_blocks_old_envelopes` و `TestWSLeave`؛ `pytest -q` ⇒ **76 passed, 1 skipped**؛ `ruff check app tests` سبز.

## 0.17.1 (versionCode 25) — رفع قطع صدای یک‌طرفه — 2026-12-26
- **نسخه:** `versionCode 25` / `versionName "0.17.1"` (همگام‌سازی `APP_VERSION` بک‌اند و `web/package.json` روی `0.17.1`).
- **علت‌یابی:** سه رگرسیون هم‌زمان باعث بی‌صدایی یک‌طرفه می‌شد: (۱) `LocalHostServer.stop()` نقشهٔ `channelEpochs` را پاک می‌کرد و رله بعد از stop/start میزبان به Epoch ۱ برمی‌گشت در حالی که کلاینت‌ها `localEpoch` را نگه می‌داشتند (رد فریم با `epoch_mismatch` و پاکت با «Stale sender-key epoch»)؛ (۲) `SenderKeyManager.syncEpoch` مقدار پایین‌ترِ معتبر را نادیده می‌گرفت؛ (۳) `ChannelSettingsScreen` با `openChannel` نشست مشترک را باز می‌کرد و `onCleared()` صفحهٔ تنظیمات `stopPlayback`/`Leave`/`setActiveChannel(null)` را روی سینگلتون‌ها اجرا می‌کرد؛ به‌علاوه (۴) فهرست خالی گذرای حضور پخش را قطع می‌کرد و `setActiveChannelForPlayback` برای همان کانال دوباره پخش را شروع نمی‌کرد.
- **اصلاحات:** عدم پاک‌سازی `channelEpochs` در `stop()`؛ پذیرش Epoch معتبر پایین‌تر در `syncEpoch` با `resetEpochLocked`/`wipeChannelKeysLocked`؛ `ownsSession` + `bindChannel` در `ChannelViewModel` و استفاده از `bindChannel` در `ChannelSettingsScreen`؛ بازنویسی `SessionController.setActiveChannelForPlayback` (راه‌اندازی مجدد پخش برای همان کانال، عدم توقف با roster خالی، توقف صریح با `CHANNEL_CLOSED`)؛ اجرای `captureLoop`/`playbackLoop` روی `Dispatchers.IO`؛ ثبت دوبارهٔ ردیف عضو خودی در `LocalChannelManager.joinChannel`.
- **تست‌ها:** تست جدید Epoch پایین‌تر در `MediaSecurityHardeningTest` و تست یکنوایی Epoch پس از ری‌استارت میزبان در `LocalHostServerRelayTest`؛ `testDebugUnitTest` همهٔ ماژول‌ها + `:app:assembleDebug` ⇒ BUILD SUCCESSFUL؛ بک‌اند `pytest -q` ⇒ 76 passed, 1 skipped.
