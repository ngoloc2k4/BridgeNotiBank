# BridgeNotiBank project rules

- This is a new independent repository. Never modify another repository or reuse its deployment resources/secrets.
- Follow PROJECT_PLAN.md and IMPLEMENTATION_PHASES.md. Android 7+, Kotlin/XML, no Accessibility/SMS, no OTP persistence/network/audio, POS has no TTS.
- Build ALL Android APKs, Gradle tests, lint and signing on GitHub Actions only. NEVER invoke Gradle/Android build locally. Static edits/inspection and non-build checks are allowed locally.
- After EVERY push, inspect the GitHub Actions run for that exact commit and follow it to completion before proceeding to the next code slice. Fix failures and push again.
- One CI workflow owns Gradle cache via gradle/actions/setup-gradle. Reuse the repository/default-branch cache. Do not enable a second Gradle cache through setup-java/actions-cache.
- Do not cache secrets/keystores at all. Development signing key is Base64 in encrypted GitHub Actions Secrets; runner temporary keystore must be deleted in an always step. Never keep a local copy after secret upload.
- Phase 0 uses optimized release APK on the actual POS. CI success is NOT hardware feasibility. Latest user authorization: continue implementing all P1-P5 code now without pausing. Hardware Go/No-Go remains an acceptance gate for deployment/release claims, not a block on coding; never fabricate results.
- D1 is the authoritative monthly event store. Telegram keeps verified long-term monthly archives. Delete only the verified old snapshot; never truncate D1 or erase device/config metadata.
- No local transaction history. Only strictly necessary daily outbox/receipt metadata; expire at VN calendar rollover before any use. Settings and pairing credentials survive rollover. Receiver/POS never persist transaction payload history.
- All cloud/bot/API credentials are entered manually in the app UI. Never hardcode or commit credentials/config for an existing project. Privileged FCM/bot backend secrets require an authenticated setup/provisioning flow; never distribute them to recipient/POS devices.
- Keep implementations small: one Android process, no dependency injection/architecture ceremony, no bank/raw notification logging.
