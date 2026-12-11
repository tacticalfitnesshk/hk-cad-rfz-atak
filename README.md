# HK CAD eSUA Daily RFZ → ATAK Pipeline

Automatically fetches Hong Kong Civil Aviation Department (CAD) **eSUA Drone Map** Restricted Flying Zones (**RFZ**) and Authorized Zones (**AZ**) every day at **06:00 HKT**, publishes clean schema-valid **KML 2.2** and compressed **KMZ** files to permanent HTTPS URLs on GitHub, maintains a 30-day rolling archive, and provides both a ready-to-import **ATAK Data Package** and an **ATAK-CIV 5.x Kotlin plugin starter project**.

---

## Permanent HTTPS Links

| File | Permanent Direct URL | Notes |
| :--- | :--- | :--- |
| **Live KMZ (Recommended for ATAK)** | `https://raw.githubusercontent.com/tacticalfitnesshk/hk-cad-rfz-atak/main/latest/HK_RFZ_Latest.kmz` | Compressed (~1 MB), fast on mobile data |
| **Live KML (Raw XML)** | `https://raw.githubusercontent.com/tacticalfitnesshk/hk-cad-rfz-atak/main/latest/HK_RFZ_Latest.kml` | Clean OGC KML 2.2 (~3 MB) |
| **Sync Status JSON** | `https://raw.githubusercontent.com/tacticalfitnesshk/hk-cad-rfz-atak/main/latest/status.json` | HKT date, RFZ/AZ counts, SHA-256 digests |

---

## How It Works

1. **Direct CAD eSUA API (No Browser Needed)**:
   - On `https://esua.cad.gov.hk/web/droneMap`, clicking **Export Data** generates `YYYYMMDD_03.zip` client-side from data returned by `POST https://esua.cad.gov.hk/web/droneMap/getData` (`date=YYYY-MM-DD`).
   - `scripts/fetch_rfz.py` calls that endpoint directly with zero third-party Python dependencies.
2. **Fixes CAD's Raw KML XML Bug**:
   - CAD's web export injects `<Style th:attr="nonce=...">` without declaring `xmlns:th`, making raw exports invalid XML for strict parsers.
   - `fetch_rfz.py` generates clean, validated KML 2.2 with shared `<Style>` definitions and two separate `<Folder>` containers:
     - **Restricted Flying Zones (RFZ)** — red (`#800000ff` fill, `#cc0000ff` border)
     - **Authorized Zones (AZ)** — amber (`#7f00aaff` fill, `#cc00aaff` border)
3. **Daily Cloud Automation (GitHub Actions)**:
   - `.github/workflows/daily-rfz-sync.yml` runs automatically at **22:00 UTC (06:00 HKT)** every day (and can also be triggered manually via **Actions → Daily HK CAD RFZ Sync → Run workflow**).
   - Validates XML & KMZ integrity before committing to `latest/` and `archive/YYYY-MM-DD_HK_RFZ.kml`.
   - Automatically prunes archive KMLs strictly older than **30 days**.

---

## Option 1: Instant Use in ATAK (No Compilation Needed)

1. Download [`atak-package/HK_CAD_RFZ_ATAK_Package.zip`](atak-package/HK_CAD_RFZ_ATAK_Package.zip) (or [`atak-package/HK_RFZ_Live.kml`](atak-package/HK_RFZ_Live.kml)) to your Android device.
2. In **ATAK**, open **Import Manager → Local SD** and select `HK_CAD_RFZ_ATAK_Package.zip` (or `HK_RFZ_Live.kml`).
3. Open **Overlay Manager → KML**:
   - Toggle **Restricted Flying Zones (RFZ)** and **Authorized Zones (AZ)** independently.
   - ATAK automatically refreshes the KML NetworkLink every 6 hours (`21600s`) from the permanent KMZ URL.

---

## Option 2: Build the ATAK-CIV 5.x Kotlin Plugin (`atak-plugin/`)

The `atak-plugin/` directory contains a complete ATAK-CIV 5.x Kotlin starter plugin (`hk.cad.rfz.atak`) featuring:
- **Offline-first startup**: Immediately loads the last cached KMZ from `/atak/overlays/hk_cad_rfz_latest.kmz`.
- **Smart daily sync**: Checks `latest/status.json` SHA-256 first to skip unchanged downloads, validates ZIP/`doc.kml` before atomic replacement, and broadcasts ATAK's native KML import intent.
- **DropDown UI panel**: Displays HKT CAD date, RFZ/AZ zone counts, sync status, custom feed URL override, and a **Refresh RFZ Now** button.

### Build Steps (with TAK.gov SDK)
1. Download the **ATAK-CIV 5.x Plugin SDK** matching `ATAK_VERSION` in `atak-plugin/gradle.properties` from [tak.gov](https://tak.gov).
2. Install the SDK Maven artifacts into `~/.m2` (per the TAK.gov SDK README) and add your debug keystore credentials in `atak-plugin/local.properties`:
   ```properties
   sdk.dir=/path/to/Android/Sdk
   takDebugKeyFile=/path/to/debug.keystore
   takDebugKeyFilePassword=android
   takDebugKeyAlias=androiddebugkey
   takDebugKeyPassword=android
   ```
3. Build the CIV debug APK:
   ```bash
   cd atak-plugin
   ./gradlew assembleCivDebug
   ```

---

## Local Development & Testing

```bash
# Run unit tests
python3 -m unittest discover -s scripts -v

# Run a manual sync locally
python3 scripts/fetch_rfz.py --out-dir . --prune-days 30
```
