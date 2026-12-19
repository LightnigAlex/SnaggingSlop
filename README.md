# Snagging

A mobile-first web app for logging and tracking snags in a new-build house, with photos and PDF export.
Built with Node + TypeScript, Express, SQLite (`node:sqlite`, no native DB driver), sharp for photos and PDFKit for reports.

## Features

- Rooms pre-loaded (grouped by floor), with open / reported / fixed counts per room
- Log a snag in a few taps: room, what's wrong, where, photos (camera or gallery), priority, category
- "Save & add another" for fast room-by-room walkthroughs
- Status workflow: **Open** → **Reported** (to builder) → **Fixed** (builder says done) → **Closed** (you've checked it). Dates are stamped automatically
- **Before** and **after** photos on each snag. Photos are resized on the phone before upload (this also converts iPhone HEIC to JPEG) and auto-rotated
- Search and filter by status
- **PDF export** with photos: a cover page with a summary table, then each snag with its details and photos. You can filter by room and status, or export a PDF of a single snag to send to the builder
- CSV export for spreadsheets
- Installable to your home screen (PWA), dark mode, safe-area aware
- Optional username/password (HTTP basic auth)

## Storage

| What | Where in container | Notes |
|---|---|---|
| Database | `/data/db/snags.db` | SQLite (WAL mode). Small. Snag details, rooms and settings |
| Photos | `/data/photos/<snag id>/…jpg` | Full (2048px), medium (1024px, used in PDFs) and thumbnail per photo |

Photos are stored as plain files rather than inside the database, so the DB stays tiny and fast and the photos can be browsed in the dataset directly.
Using **two datasets** lets you snapshot and replicate them separately. One dataset with `db/` and `photos/` folders also works fine.

> Keep the DB on a local dataset (host path), not an SMB/NFS share. SQLite locking doesn't work reliably over network filesystems.

## Running on TrueNAS SCALE (24.10 Electric Eel or later)

1. **Create datasets**, e.g. `tank/apps/snagging/db` and `tank/apps/snagging/photos` (preset: *Apps*).
2. **Permissions**: give the `apps` user (UID/GID 568) *Modify* on both (Datasets → Edit Permissions → Add item → User: apps).
3. **Get an image.** Pushing to `main` runs the GitHub Action in `.github/workflows/docker.yml`, which publishes `ghcr.io/lightnigalex/snaggingslop:latest`.
   If the repo is private, either make the package public (GitHub → Packages → snaggingslop → Package settings → Change visibility) or add ghcr.io credentials in TrueNAS (Apps → Configuration → Manage Container Image Registries).
4. **Install**: Apps → Discover Apps → ⋮ → **Install via YAML**, and paste in [`docker-compose.yaml`](docker-compose.yaml) with your dataset paths filled in.
   (Alternatively use *Custom App*: image `ghcr.io/lightnigalex/snaggingslop`, tag `latest`, container port 3000, two host-path storage mounts to `/data/db` and `/data/photos`, run as user/group 568.)
5. Open `http://<truenas-ip>:3080` on your phone, then use **Add to Home Screen**.

**Backups**: set up periodic snapshot tasks on the two datasets. The DB is in WAL mode, so a snapshot is crash-consistent.

### Environment variables

| Variable | Default | |
|---|---|---|
| `PORT` | `3000` | Listen port inside the container |
| `DB_DIR` | `/data/db` | SQLite location |
| `PHOTOS_DIR` | `/data/photos` | Photo storage |
| `AUTH_USER` / `AUTH_PASSWORD` | unset | Set both to require a login |
| `MAX_UPLOAD_MB` | `30` | Per-photo upload limit |
| `TZ` | `Europe/London` | Used for dates on reports |

If you expose the app outside your LAN, put it behind a reverse proxy with HTTPS and set `AUTH_USER`/`AUTH_PASSWORD`.

## Android app

`android/` is a native Android app (Kotlin + Jetpack Compose) built for the job: walking round a half-finished house with patchy signal, possibly nowhere near the NAS.

<p>
<img src="docs/screenshots/01-home.png" width="200" alt="Rooms">
<img src="docs/screenshots/02-room-list.png" width="200" alt="Snags in a room">
<img src="docs/screenshots/03-snag-detail.png" width="200" alt="Snag detail">
<img src="docs/screenshots/09-home-offline.png" width="200" alt="Working offline">
</p>

- **Works offline.** Everything is kept on the phone. Snags, edits, status changes and photos you make with no connection are saved straight away and queued, then upload in order when the NAS is reachable again (on reopening the app, pulling to refresh, or in the background via WorkManager). The cloud icon shows how many changes are waiting.
- **Safe to retry.** Snags and photos get their ids on the phone, so a retried upload can never create duplicates.
- **Photos:** take them with the camera or pick several from the gallery (no permissions needed). They're straightened using EXIF and shrunk to 2560px on the phone. Mark each as *before* or *after*, swipe through them, and pinch or double-tap to zoom.
- **Swipe a snag right** to move it on to the next status (open → reported → fixed → closed), with Undo.
- **Save & add another** keeps the room selected for quick room-by-room walkthroughs.
- **PDF and CSV exports:** Open, Share (e.g. email the PDF to the builder) or Save to Downloads. Exports are generated by the server, so they need a connection; any offline changes are uploaded first so they're included.
- Material You colours, dark mode, login support if you set `AUTH_USER`/`AUTH_PASSWORD`.

On first launch it asks for your TrueNAS address, e.g. `192.168.1.50:3080`. You can change it later under Settings → Server.

**No NAS? Use it on the phone only.** Choose *Use on this phone only* at setup and everything (rooms, snags, photos, property details) is stored on the phone, with PDF and CSV reports generated on the phone too. If you get a NAS later, Settings → *Connect a NAS* uploads all your snags and photos to it (rooms are matched by name; missing ones are created) and the app syncs from then on. In phone-only mode, uninstalling the app deletes your snags, so export a PDF now and then.

**Getting the APK**: every push to `main` runs `.github/workflows/android.yml`, which tests the app against a real server and then attaches `snags.apk` to the **"Android app (latest)"** release on GitHub. Open that on your phone, download `snags.apk` and open it. Android asks you to allow installs from your browser or file manager the first time.

All builds are signed with the same key (`android/app/snags.keystore`, committed on purpose), so new versions install over old ones and keep your data. That key is only for sideloading. Don't reuse it for a Play Store release.

Plain `http://` is allowed because the app is meant for your home network. Away from home, use a VPN to the NAS (e.g. Tailscale) or a reverse proxy with HTTPS. User-installed CA certificates are trusted, so a self-signed certificate works once its CA is installed on the phone.

### Android development

Needs JDK 17+ and the Android SDK (or Android Studio: open the `android/` folder).

```bash
cd android
./gradlew assembleRelease            # app/build/outputs/apk/release/app-release.apk
```

The tests run on the JVM with Robolectric (no emulator needed) against a real server:

```bash
npm start &                                     # from the repo root, with an empty data dir
node scripts/seed-demo.cjs http://127.0.0.1:3000
cd android && SNAGS_SERVER=http://127.0.0.1:3000 ./gradlew recordRoborazziDebug
```

That runs end-to-end sync tests (offline create/edit/delete, photo upload, retry safety, conflicts with web edits), phone-only mode (including on-device reports and moving to a NAS), UI flows (first-run setup, logging a snag through the form), and writes screenshots of every screen to `android/app/screenshots/`. Without `SNAGS_SERVER` set, only the phone-only tests run; the rest are skipped.

Code layout: `data/` holds the Room database, outbox and sync (`Repository.kt`), HTTP client (`Api.kt`) and photo processing. `ui/` holds the Compose screens.

## Development

```bash
npm install
npm run dev          # builds server + client, serves on http://localhost:3000, data in ./data
```

- `src/server`: Express API, SQLite schema and migrations (`db.ts`), photo processing (`photos.ts`), PDF/CSV export (`export.ts`)
- `src/client/app.ts`: the front end (no framework), compiled to `public/js/app.js`
- `public/`: HTML, CSS, manifest, icons (`npm run icons` regenerates the PNGs from `icon.svg`)

Requires Node 22.13+ (for built-in `node:sqlite`). The Docker image uses Node 24.
