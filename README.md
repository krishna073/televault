# TELEVAULT

Krishna's premium, English-only Android app for unlimited Telegram backup
through his own account (2 GB per file). Demo 1 Midnight + Icon E Cloud Lock.
Target: Pixel 8 (arm64-v8a only in the APK).

## Stages (one at a time, test on the Pixel 8 before the next)

- **Stage 1 — test now:** Account 1 login (api_id/api_hash + phone + OTP + 2FA),
  create/find the private TELEVAULT channel, manual upload (original quality,
  progress, cancel), gallery from channel history, download a file back to
  Downloads/TeleVault. Daily upload limit (50/100, default on, Asia/Dhaka day)
  is already integrated cleanly, so it protects the account during testing.
- **Stage 2 — built, test after Stage 1 passes:** Account 2 slot, account
  switching, both accounts administrator of the SAME TELEVAULT channel
  (control only, no mirror/double upload). Second account rediscovers the
  shared channel; it never creates a duplicate.
- **Stage 3 — built, test after Stage 2 passes:** auto backup of camera
  photos/videos (MediaStore, Wi-Fi-only default on, JobScheduler every 6h),
  virtual folders polish.
- **Then roadmap 1–10, one at a time, demo before each:** Vault Health,
  Free Space Safely, Secret Folder, On This Day, Emergency Wallet,
  Duplicate Cleaner, TV Mode (KD TV Cast), Trip Album, Trash (30-day),
  Document Search. The local index (`index.tsv`: name, size, folder, upload
  date, source MediaStore id/path, Telegram message/file ids, SHA-256 hash,
  kind, mime) is ready for these; captions also carry folder/name/hash/src.

## Build

`./build-manual.sh 1.0 1` — manual javac + d8 + aapt2 (no Gradle).
Signing key: `signing/televault.keystore` + `signing/pass.txt` — private,
never deliver, reuse for every update.

## TDLib source verification (30 Dec 2026)

- `io.github.tdlib-android:core:0.1.7` from Maven Central (TDLib 1.8.73).
- AAR SHA-256 `806f46c3…a6b` matches Maven Central's published `.sha256`.
- AAR contents: only `org.drinkless.tdlib` classes (Client/TdApi, 4021
  entries, no other packages) + `libtdjni.so` for 4 ABIs; only arm64-v8a
  is packaged in our APK.
- arm64 `libtdjni.so` SHA-256 `a10e37f2…d49` matches the checksum published
  in the project's GitHub Release v0.1.7.
- Project CI (`.github/workflows/build.yml`) builds each ABI in Docker from
  upstream `tdlib/td` at the pinned version in `TDLIB_VERSION`, then
  publishes to Maven Central + GitHub Release with checksums.
- Residual risk: this is a community prebuilt, not built by us from source.
  We verified hashes across two independent distribution points and read
  the CI recipe, but we did not rebuild TDLib ourselves, so trust in the
  maintainer's CI remains. Building from source is the future hardening step.

## Tests

- `test/MetaTest.java` — 31 JVM checks: caption round-trip (folder/name/
  hash/source id, special chars), dedupe keys, 2 GB limit, human sizes,
  phone masking, friendly errors, daily-limit logic, Asia/Dhaka date
  rollover, flood-wait parsing. All pass.
- `test/RenderTest.java` — Robolectric renders of setup/home/gallery/
  settings saved as `test-render-*.png` (sample data only).
- APK: aapt2 badging (sdk 24 / target 34), apksigner v2+v3 verify,
  contents = manifest + icon + resources + classes.dex + arm64 libtdjni.so.
- NOT tested (needs Krishna's credentials on his Pixel 8): real Telegram
  login, channel creation, upload/download, second-account takeover,
  auto backup job. First real use is a bounded test (see report).

