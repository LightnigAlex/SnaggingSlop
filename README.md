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

`android/` holds a small native Android app (Kotlin, ~2 MB) that wraps the web app. On first launch you enter your TrueNAS address, e.g. `192.168.1.50:3080`. It adds the things a browser tab doesn't do well:

- Opens the camera or gallery straight from the photo buttons
- PDF/CSV exports download inside the app, then **Open**, **Share** (e.g. email the PDF to the builder) or **Save to Downloads**
- "Share as text" on a snag uses the Android share sheet
- Login prompt if you set `AUTH_USER`/`AUTH_PASSWORD`, remembered on the phone
- Full-screen, follows light/dark mode, back button works through the app's pages
- Settings → Android app → **Change server address**

Because the UI is loaded from your server, updating the server updates the app. You only need a new APK if the Android code itself changes.

**Getting the APK**: every push to `main` that touches `android/` runs `.github/workflows/android.yml` and attaches `snags.apk` to the **"Android app (latest)"** release on GitHub (every run also keeps it as a build artifact). Open that release on your phone, download `snags.apk` and open it. Android will ask you to allow installs from your browser or file manager the first time.

All builds are signed with the same key (`android/app/snags.keystore`, committed on purpose), so new versions install over old ones and keep your settings. That key is only for sideloading. Don't reuse it for a Play Store release.

The app allows plain `http://` because it's meant for your home network. To use it away from home, use a VPN (e.g. Tailscale or WireGuard on TrueNAS) or a reverse proxy with HTTPS. It also trusts user-installed CA certificates, so a self-signed certificate works once its CA is installed on the phone.

Build it yourself with the Android SDK and JDK 17+: `cd android && ./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`.

## Development

```bash
npm install
npm run dev          # builds server + client, serves on http://localhost:3000, data in ./data
```

- `src/server`: Express API, SQLite schema and migrations (`db.ts`), photo processing (`photos.ts`), PDF/CSV export (`export.ts`)
- `src/client/app.ts`: the front end (no framework), compiled to `public/js/app.js`
- `public/`: HTML, CSS, manifest, icons (`npm run icons` regenerates the PNGs from `icon.svg`)

Requires Node 22.13+ (for built-in `node:sqlite`). The Docker image uses Node 24.
