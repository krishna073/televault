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
  kind, mime, media key) is ready for these. Since v1.0.5 channel
  captions are one clean line ("📁 Pictures / Screenshots") with the
  original file name; metadata lives in a hidden televault-index.json
  channel file (throttled sync, only the latest kept, not counted in the
  daily limit). Legacy TELEVAULT/1 captions still parse and merge.

## Build

`./build-manual.sh 1.0.13 14` — manual javac + d8 + aapt2 (no Gradle).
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

- `test/MetaTest.java` — 247 JVM checks: clean + legacy caption parsing,
  hidden index JSON round-trip/merge/throttle, dedupe keys, 2 GB limit,
  human sizes,
  phone masking, friendly errors, daily-limit logic, Asia/Dhaka date
  rollover, flood-wait parsing. All pass.
- `test/RenderTest.java` — Robolectric renders of setup/home/gallery/
  settings/folders/folder-grid/choose-folders saved as `test-render-*.png`
  (sample data only).
- APK: aapt2 badging (sdk 24 / target 34), apksigner v2+v3 verify,
  contents = manifest + icon + resources + classes.dex + arm64 libtdjni.so.
- NOT tested (needs Krishna's credentials on his Pixel 8): real Telegram
  login, channel creation, upload/download, second-account takeover,
  auto backup job. First real use is a bounded test (see report).

## v1.0.1 (30 Dec 2026, versionCode 2)

- Preview B details card: tapping a gallery file now opens an in-app
  preview (thumbnail only, Name/Size/Folder/Backed up) — viewing never
  downloads the original. Download happens only via "Download original"
  (progress + cancel; "Open downloaded file" when already saved).
  Video preview shows play mark + duration/size badge.
- In-app auto-update from GitHub Releases of krishna073/televault:
  check on every app open via the releases/latest redirect route (no
  GitHub API), "New update available" prompt (Update now / Later),
  asset always named exactly `televault.apk`, downloaded APK verified
  (package, newer versionCode, same signing certificate) before the
  installer opens. Manual "Check for updates" in Settings.
  Note: installed v1.0 has no updater, so v1.0.1 is one manual install;
  from v1.0.1 onward updates arrive in-app.
- Release rule: tag `vX.Y.Z`, asset named exactly `televault.apk`.

## Building from a fresh clone

`libs/core-0.1.7.aar` (40 MB) is not in git. Download
`io.github.tdlib-android:core:0.1.7` from Maven Central, verify its
SHA-256 is `806f46c3bb0a5dbb38282fd72ec1f89c72566f4f3363be2c6190e8814acb2a6b`,
place it at `libs/core-0.1.7.aar`, then run
`./build-manual.sh 1.0.13 14`. Signing keystore is private and not in git;
a fresh clone must generate its own key (updates then will not install
over Krishna's builds).

## v1.0.2 (30 Dec 2026, versionCode 3)

- Preview B+: full-width tall preview with details card below, tap for
  full-screen view with pinch-to-zoom and double-tap zoom. Viewing fetches
  only a medium preview (largest TDLib photo size that is not the original,
  or the document/video thumbnail) — never the original file.
- Preview cache hard-capped at 200 MB in a dedicated `preview-cache`
  directory: oldest (least recently used) previews are evicted first,
  enforced after each preview download and on app start. Settings shows
  the current cache size with a "Clear cache" button. Clearing/eviction
  never touches Downloads/TeleVault originals or the local index.
- This release is the auto-update proof: installed v1.0.1 should prompt
  "New update available" on app open.

## v1.0.3 (30 Dec 2026, versionCode 4)

- Auto-backup scan fix: the old MediaStore query put `LIMIT 1000` inside the
  sortOrder string, which Android 11+ rejects ("Invalid token LIMIT"), and
  the exception was swallowed — every scan silently found nothing. The query
  now uses structured Bundle arguments (API 30+), and every failure is
  reported honestly ("Found X files in Y folders, Z new — uploading N",
  permission problems named, Settings shows the last scan result).
- Exact phone folders (TeraBox-style): auto backup covers ALL image/video
  folders, stored under their exact relative paths (DCIM/Camera,
  Pictures/Screenshots, WhatsApp/Media/WhatsApp Images, Download, ...).
  Folders screen lists exact paths with counts + total size; inside a folder
  is a 3-column thumbnail grid with video duration badges; Choose folders
  has per-folder ON/OFF toggles (default ON). Gallery chips: All / Photos /
  Videos / folders.
- Restore returns photos/videos to the exact phone folder via MediaStore,
  other files to Downloads/<same path>; never overwrites (unique name).
- Queue/copy capped to today's remaining daily allowance and a 200 MB
  copy-cache budget; stale auto-backup copies are cleared before a scan.

## v1.0.4 (30 Dec 2026, versionCode 5)

- Folders screen is now Google Photos Collections-style: 2-column folder
  cards with a large cover (newest backed-up thumbnail already in the
  200 MB preview cache — opening Folders downloads nothing; placeholder
  with the folder initial when nothing is cached), display name
  (Camera / Screenshots / WhatsApp Images), "N items" backed-up count,
  exact path small underneath, and a status badge (✓ Safe / ON / OFF).
  Cards sort most-backed-up first; empty legacy "Camera"/"All files"
  defaults no longer duplicate real phone-folder cards.
- Inside a folder: date-grouped 4-column thumbnail grid (Today /
  Yesterday / date, Asia/Dhaka, by backup date), video duration badge,
  tap opens Preview B+. Rendered in pages of 160 with "Show more" so a
  3,000-file folder stays smooth; thumbnails load only for the shown
  page and originals are never downloaded for the grid.
- Upload queue fix: a new scan's cap now subtracts files already
  waiting, and files already queued are skipped — repeated scans can no
  longer stack the queue past the daily allowance (the "108 in
  progress" bug). One scan at a time from the UI.
- Upload stall watchdog: progress is matched by file id, local path, or
  active same-size upload, and actively polled from TDLib every 15s, so
  the % moves even if update events are missed. No progress shows an
  honest waiting status (file, size, %, seconds), then the stuck pending
  message is deleted, the queue moves to the next file, and the stuck
  one retries after the queue — bounded per file (90s for files up to
  10 MB, 150s to 100 MB, 240s above; max 2 retries, then skipped for
  the next backup, never marked done, never lost). FLOOD_WAIT retries
  delete the failed message first so they cannot duplicate. Only one
  upload queue/TDLib client runs at a time (periodic job skips while the
  app is connected); copy-cache budget counts copies from earlier scans
  and copy names are unique per queueing. Long file names are
  middle-truncated in status lines; Home Uploads card shows
  "N queued · Today: X / 50".
- Needs attention: a file that stalls/errors after bounded retries is
  skipped (queue continues immediately) and recorded persistently
  (name, exact folder, size, plain-English reason, time, media key) in
  a dark-premium "Needs attention" list, reachable from the Home
  Uploads card and Settings with a count. "Retry all" re-queues within
  Wi-Fi-only + daily-limit rules; a later success removes the file from
  the list. Failed files are never marked done and never deleted from
  the phone; auto scans do not silently re-queue a listed file the same
  day (Retry all any time, or a later day's scan).

## v1.0.5 (30 Dec 2026, versionCode 6)

- Clean channel messages (Krishna chose "name + folder"): new uploads keep
  the original file name (no numeric prefix) and a one-line caption
  "📁 Pictures / Screenshots" / "📁 WhatsApp Images" / "📁 DCIM / Camera".
- Metadata moved to a hidden `televault-index.json` document in the channel
  (name, exact folder, size, hash, source/media key, upload date, Telegram
  message/file ids). Synced after upload batches, throttled to at most
  4/day with a 10-minute gap, never counted in the daily file limit, and
  the previous index message is deleted so only the latest remains.
- Back-compat: legacy `TELEVAULT/1` captions still parse; refresh merges
  the channel index (exact folders, media keys for dedupe/takeover);
  existing channel messages are not edited or deleted.

## v1.0.6 (30 Dec 2026, versionCode 7)

- Live counts: every settled upload (success, failure or skip) folds into
  the local list immediately, so Home total, Photos/Videos/Folders/
  Uploads cards, Today X/50, Gallery/Folders counts and the Needs
  attention count move without pressing Refresh. Re-renders are coalesced
  (~3/sec), keep the current screen and scroll position, never interrupt
  Preview/fullscreen, and make no extra Telegram calls.
- Cold start loads the persisted local index first, so correct counts
  (e.g. 116 files) show from the first frame instead of a wrong "1 file";
  a throttled background channel refresh on open then reconciles and
  updates counts live ("Checking vault…" while it runs). Manual
  "Refresh vault" still always runs.

## v1.0.7 (31 Dec 2026, versionCode 8)

- Count honesty: channel reconciliation now union-merges with the known
  vault list instead of replacing it, the chat is opened before history
  is read, and paging continues while the channel reports more history.
  A partial history load (1 file returned for a 146-file vault) can no
  longer shrink Home counts or the saved counts; a partial result is
  retried once in the background.
- Queue refill: the upload queue is memory-only, so opening the app —
  and finishing each upload batch — now rescans phone folders silently
  and refills the queue up to today's remaining daily allowance
  (auto-backup, Wi-Fi-only, per-folder toggles, dedupe and
  Needs-attention rules unchanged). A killed process no longer stops
  the day short of the limit (28/100 on 31 Dec 2026). The periodic
  BackupJob likewise rescans between batches. Home status is honest:
  "All backed up" only when a scan finds nothing left, otherwise
  "More to back up" / "Daily limit reached" / "Auto backup is off".
- Takeover protection: the other account's member status is checked
  first; already-admin shows the success note, and a failed re-add can
  never overwrite it with a false warning. Manual-add guidance appears
  only when the account truly is not admin/member.
- Notifications: tapping a backup notification opens the app (existing
  task to front); progress stays ongoing, completion/failure does not
  and dismisses on tap.

## v1.0.8 (31 Dec 2026, versionCode 9)

- Small About card at the bottom of Settings: "Developed by Krishna
  Dhar" with a clickable facebook.com/krishnadhar002 link. Nothing else
  changed.

## v1.0.9 (31 Dec 2026, versionCode 10)

- Crash fix: on Krishna's Pixel 8 the app intermittently closed the
  moment it opened. Cause: the background channel-index merge read and
  mutated the live vault list while a settled upload added to it on the
  main thread (concurrent modification), an overlap v1.0.7's
  rescan-on-open made likely. Now the live list is only touched on the
  main thread: background threads merge a plain-record snapshot and
  results are applied back on the main thread matched by identity
  (message id, then name+size), never by position. The upload queue is
  synchronised (scan threads add, main thread polls), silent rescan
  never runs while the app's own uploader is running, and background
  scan/merge failures surface as an honest scan error instead of
  crashing the app.
- Krishna's rule: auto upload starts 10 seconds after entering the
  app, not instantly — the channel check and list merge settle first.
  One timer at a time (re-entry/account switch replaces it); manual
  backup/upload/retry stay immediate and cancel the timer; batch-end
  refill is unchanged.
- Tests: 199 JVM checks; 9 Robolectric tests including merge-while-
  upload-settles race, 10-second delay (no scan before, scan after,
  no stacked timers, manual immediate), no rescan while uploading,
  and concurrent queue access. Home/Settings renders inspected.

## v1.0.10 (1 Jan 2027, versionCode 11)

- Fail-safe startup: v1.0.9 crashed on launch every time on Krishna's
  Pixel 8 with existing data (splash only, back to launcher). The
  launch path had no guard around TDLib start, so any connection-start
  failure (native/database) killed the app before Home. Now: a startup
  marker (committed to prefs before connecting, cleared on reaching
  Home or on normal exit) makes the next launch open Home in safe mode
  instead of crash-looping; the first launch after upgrading from
  <=1.0.9 also opens safe Home first. Safe Home shows counts/index and
  offers "Try connecting again" and "Reset connection" (moves the
  possibly damaged TDLib database aside, clears its key, logs in fresh;
  channel files/settings/index untouched). TDLib start, callbacks,
  update check, preview-cache and background job failures are caught
  and reported honestly, never crash. 10-second auto-upload delay,
  daily limit, design and English UI unchanged.
- Tests: 199 JVM checks; 11 Robolectric tests including upgrade-state
  safe Home (161 files, 28 folders, Bengali names, malformed index
  lines), incomplete-startup safe Home, and TDLib-init-failure landing
  on safe Home. Home (safe) / Settings renders inspected; Settings
  shows version 1.0.10.

## v1.0.11 (1 Jan 2027, versionCode 12)

- Upload stall fix: on Krishna's Pixel 8 uploads silently stopped for
  a full hour (203 files, Today 38/100, 49 queued, nothing succeeding
  or failing). Causes: a dead Telegram connection made the watchdog
  rotate stalled files to the queue end (3 stalls to skip x 49 files
  = 73-minute silent cycle, no reconnect ever attempted); no
  foreground service/wake lock, so screen-off/background stopped
  uploads; an exception while a job settled could leave running=true
  with the queue dead. Now: connection-aware watchdog (3 consecutive
  no-progress stalls restart the Telegram connection in place and
  resume, Home shows "Connection lost — reconnecting…" + stall
  elapsed, 2-minute restart cooldown, queue waits honestly for auth
  instead of failing files); a file stalls twice -> Needs attention;
  finishCurrent is finally-style and every listener callback is
  exception-guarded so the next file always starts; UploadService
  foreground service + wake lock + tap-to-open notification while
  uploading (stops on finish/cancel/daily-limit pause), Wi-Fi-only
  and daily limit still enforced. Safe-Home startup, 10-second
  entry delay, design and English UI unchanged.
- Tests: 229 JVM checks; 14 Robolectric tests including listener
  exception not killing the queue, second stall skipping to Needs
  attention, and foreground-service notification. Home/Settings
  renders inspected; Settings shows version 1.0.11.

## v1.0.12 (1 Jan 2027, versionCode 13)

- Reconnect fix: v1.0.11 detected a dead connection honestly but
  its reconnect opened a new TDLib client before the old one had
  closed; the two fought over one database, the old client's late
  updates corrupted the new client's state, and "reconnecting…"
  ran 7+ minutes with no progress (212 files, Today 47/100, while
  the Telegram app itself worked after a Wi-Fi-to-LTE switch).
  Now recovery is a bounded ladder: soft probe (SetNetworkType +
  real request, requiring Telegram's own connection state ready),
  then proper close-then-open restarts (wait for
  AuthorizationStateClosed, per-client generation identity so late
  updates/callbacks from a replaced client cannot touch the new
  one, slot-level close coordination across reconnect/account
  switch/BackupJob), verified by probe before uploads resume;
  after that an honest pause ("Connection could not be restored —
  uploads paused, will retry automatically") with files staying
  queued and periodic retry — never infinite reconnecting.
  Status shows attempt/phase/elapsed for screenshots. A stalled
  file's pending message is reconciled before resend (settled as
  success if it really sent, deleted otherwise) so recovery cannot
  duplicate files. Network switches are told to TDLib via
  SetNetworkType; Wi-Fi-only pauses uploads honestly on mobile
  data and resumes when Wi-Fi returns. Safe-Home, 10-second entry
  delay, daily limit, foreground service, design and English UI
  unchanged.
- Tests: 229 JVM checks; 15 Robolectric tests including the full
  recovery ladder pausing honestly with the file still queued.
  Home/Settings renders inspected; Settings shows version 1.0.12.

## v1.0.13 (1 Jan 2027, versionCode 14)

- Stability only, per Krishna's two criteria: all files upload
  properly, and uploads do not stop in the middle. No new
  features; roadmap frozen until uploads run stable for days.
- Auto backup demand is persistent: a transient unmet condition
  at the 10-second entry timer (connection not ready, Wi-Fi check
  during a Wi-Fi/LTE switch, paused empty uploader) retries every
  30 seconds and on Wi-Fi return until a scan really runs, with
  an honest Home waiting reason. Repeated onReady no longer
  postpones the entry deadline. Batch end refills until the
  daily limit or no new files, in a finally block so a toast or
  refresh error cannot end the session.
- Upload queue persists on the phone and restores after app
  death without duplicating files already in the vault.
- Connecting screen times out to safe Home (counts/list, Try
  connecting again / Reset connection); a missed ready callback
  still lands on Home; re-entry reuses a live connection.
- Tests: 247 JVM checks; 19 Robolectric tests including transient
  Wi-Fi wait retry, connecting timeout safe Home, missed ready
  callback, and persisted queue restore. Home/Settings renders
  inspected; Settings shows version 1.0.13.
