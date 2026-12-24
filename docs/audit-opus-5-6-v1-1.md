# Audit Opus 5.6 — implémentation v1.1 (branche audit-opus-5-6-v1-1)

Implemented from the 2026-12-24 audit, with owner authorization. Not merged to main.

## Done
- Whole `SecurityConfig` encrypted at rest (AES-256-GCM, Android Keystore) in one
  `config_encrypted_v2` blob; legacy plaintext keys migrated then erased.
- Weak/default PINs (`1234`, `0000`, repeats, sequences) rejected in repository,
  ViewModel and UI paths; default PIN never verifies.
- `GestureMatcher`: bounding-box centering (translation invariance), mirror guard,
  configurable threshold (`gestureMatchThreshold`, 0.50–0.90), bounds bug fixed.
- Optional double lock: gesture/taps/quadrants then emergency PIN
  (`requirePinAfterGesture`, off by default).
- Encrypted journal export payload (`exportEncryptedEvents()`).
- Unique monotonic `SecurityEvent` ids.
- Real backup rules: all domains excluded from cloud backup and device transfer.
- Motion raw-accelerometer fallback threshold recalibrated (×1.15).
- Tests: `AuditV11Test` (gesture mirror/translation/threshold, weak PIN, encrypted
  config + no plaintext keys, event ids, motion fallback, journal export).

## Deliberately not applied
- `namespace` vs `applicationId` alignment: changing either can break updates and
  signing continuity for installed users. Proposal only; owner decision required
  with a new signing key outside the repo (old key compromised, purged 2026-12-21).
- `SYSTEM_ALERT_WINDOW` overlay, `DevicePolicyManager`, SOS photo/SMS: sensitive
  permissions, not enabled. To be added only as explicit opt-in options with
  Play-policy review; current LockTask + anti-home behaviour unchanged.
- Settings UI switches for the new options: config + ViewModel APIs are in place;
  UI wiring is a follow-up so this PR stays reviewable.

## Verification
- No local JDK/Android SDK in the authoring environment: compilation and tests run
  in GitHub Actions (`test` job on pull requests to main).
