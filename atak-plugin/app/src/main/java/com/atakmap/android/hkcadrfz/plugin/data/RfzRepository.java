package com.atakmap.android.hkcadrfz.plugin.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Xml;

import com.atakmap.android.maps.MapView;
import com.atakmap.coremap.log.Log;
import com.atakmap.coremap.maps.coords.GeoPoint;

import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.atakmap.android.hkcadrfz.plugin.BuildConfig;
import com.atakmap.android.hkcadrfz.plugin.model.RfzZone;

/**
 * Fetches daily HK CAD RFZ/AZ KMZ + status.json from GitHub, verifies SHA-256,
 * caches atomically for offline use, and parses doc.kml with Android's XmlPullParser.
 */
public final class RfzRepository {

    private static final String TAG = "HkCadRfzRepo";
    private static final String PREFS_NAME = "hk_cad_rfz_prefs";
    private static final String CACHE_FILENAME = "hk_cad_rfz_latest.kmz";
    private static final String KEY_CAD_DATE = "cad_date";
    private static final String KEY_LAST_SYNC = "last_sync";
    private static final String KEY_KMZ_SHA256 = "kmz_sha256";

    public static final class SyncResult {
        public final boolean ok;
        public final boolean fromNetwork;
        public final String message;
        public final String cadDateHkt;
        public final String lastSyncHkt;
        public final int rfzCount;
        public final int azCount;
        public final List<RfzZone> zones;

        public SyncResult(
                boolean ok,
                boolean fromNetwork,
                String message,
                String cadDateHkt,
                String lastSyncHkt,
                int rfzCount,
                int azCount,
                List<RfzZone> zones) {
            this.ok = ok;
            this.fromNetwork = fromNetwork;
            this.message = message;
            this.cadDateHkt = cadDateHkt;
            this.lastSyncHkt = lastSyncHkt;
            this.rfzCount = rfzCount;
            this.azCount = azCount;
            this.zones = zones == null ? Collections.emptyList() : Collections.unmodifiableList(zones);
        }
    }

    public interface Callback {
        void onResult(SyncResult result);
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile SyncResult latestResult;

    public RfzRepository(Context pluginContext) {
        MapView mv = MapView.getMapView();
        this.context = (mv != null && mv.getContext() != null) ? mv.getContext() : pluginContext;
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public SyncResult getLatestResult() {
        return latestResult;
    }

    public File getCachedKmzFile() {
        return new File(context.getFilesDir(), CACHE_FILENAME);
    }

    public void loadCachedAndSync(boolean forceDownload, Callback callback) {
        executor.execute(() -> {
            // 1. Immediately emit cached zones if present
            File cacheFile = getCachedKmzFile();
            if (!forceDownload && cacheFile.exists() && cacheFile.length() > 0) {
                try {
                    List<RfzZone> cachedZones = parseKmz(cacheFile);
                    SyncResult cachedResult = buildResult(
                            true,
                            false,
                            "Loaded cached RFZ (" + prefs.getString(KEY_CAD_DATE, "offline") + " HKT) — checking GitHub...",
                            prefs.getString(KEY_CAD_DATE, "--"),
                            prefs.getString(KEY_LAST_SYNC, "Cached"),
                            cachedZones);
                    latestResult = cachedResult;
                    deliver(callback, cachedResult);
                } catch (Exception e) {
                    Log.w(TAG, "Cached KMZ unreadable; fetching fresh copy", e);
                }
            }

            // 2. Fetch live status.json & KMZ from GitHub
            SyncResult liveResult = syncFromGitHubBlocking(forceDownload);
            latestResult = liveResult;
            deliver(callback, liveResult);
        });
    }

    private SyncResult syncFromGitHubBlocking(boolean forceDownload) {
        File cacheFile = getCachedKmzFile();
        try {
            String remoteSha = "";
            String cadDate = todayHktString();

            try {
                byte[] statusBytes = httpGetBytes(BuildConfig.DEFAULT_STATUS_URL);
                JSONObject statusObj = new JSONObject(new String(statusBytes, StandardCharsets.UTF_8));
                remoteSha = statusObj.optString("kmz_sha256", "");
                cadDate = statusObj.optString("cad_date_hkt", cadDate);
            } catch (Exception e) {
                Log.w(TAG, "status.json lookup failed; falling back to direct KMZ fetch: " + e.getMessage());
            }

            String savedSha = prefs.getString(KEY_KMZ_SHA256, "");
            if (!forceDownload && cacheFile.exists() && cacheFile.length() > 0
                    && !remoteSha.isEmpty() && remoteSha.equalsIgnoreCase(savedSha)) {
                List<RfzZone> zones = parseKmz(cacheFile);
                String nowHkt = nowHktTimestamp();
                prefs.edit().putString(KEY_LAST_SYNC, nowHkt).apply();
                return buildResult(
                        true,
                        true,
                        "Up to date • CAD " + cadDate + " HKT • Checked " + nowHkt,
                        cadDate,
                        nowHkt,
                        zones);
            }

            byte[] kmzBytes = httpGetBytes(BuildConfig.DEFAULT_KMZ_URL);
            String actualSha = sha256Hex(kmzBytes);
            if (!remoteSha.isEmpty() && !remoteSha.equalsIgnoreCase(actualSha)) {
                throw new IllegalStateException("KMZ SHA-256 mismatch");
            }

            File tmpFile = new File(context.getFilesDir(), CACHE_FILENAME + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                fos.write(kmzBytes);
            }

            List<RfzZone> parsedZones = parseKmz(tmpFile);
            if (parsedZones.isEmpty()) {
                tmpFile.delete();
                throw new IllegalStateException("Parsed 0 zones from downloaded KMZ");
            }

            if (cacheFile.exists()) {
                cacheFile.delete();
            }
            if (!tmpFile.renameTo(cacheFile)) {
                throw new IllegalStateException("Failed to move cached KMZ into place");
            }

            String nowHkt = nowHktTimestamp();
            prefs.edit()
                    .putString(KEY_CAD_DATE, cadDate)
                    .putString(KEY_LAST_SYNC, nowHkt)
                    .putString(KEY_KMZ_SHA256, actualSha)
                    .apply();

            return buildResult(
                    true,
                    true,
                    "Live • CAD " + cadDate + " HKT • Synced " + nowHkt + " (" + (kmzBytes.length / 1024) + " KB)",
                    cadDate,
                    nowHkt,
                    parsedZones);
        } catch (Exception e) {
            Log.e(TAG, "GitHub RFZ sync failed", e);
            if (cacheFile.exists() && cacheFile.length() > 0) {
                try {
                    List<RfzZone> fallbackZones = parseKmz(cacheFile);
                    String cadDate = prefs.getString(KEY_CAD_DATE, "--");
                    String lastSync = prefs.getString(KEY_LAST_SYNC, "Offline");
                    return buildResult(
                            false,
                            false,
                            "Offline cache (" + cadDate + " HKT) • " + e.getMessage(),
                            cadDate,
                            lastSync,
                            fallbackZones);
                } catch (Exception ignored) {
                }
            }
            return new SyncResult(
                    false,
                    false,
                    "Sync error: " + e.getMessage(),
                    "--",
                    "Never",
                    0,
                    0,
                    Collections.emptyList());
        }
    }

    private static SyncResult buildResult(
            boolean ok,
            boolean fromNetwork,
            String message,
            String cadDate,
            String lastSync,
            List<RfzZone> zones) {
        int rfz = 0;
        int az = 0;
        for (RfzZone z : zones) {
            if (z.isAz()) az++; else rfz++;
        }
        return new SyncResult(ok, fromNetwork, message, cadDate, lastSync, rfz, az, zones);
    }

    public static List<RfzZone> parseKmz(File kmzFile) throws Exception {
        try (ZipFile zipFile = new ZipFile(kmzFile)) {
            ZipEntry entry = zipFile.getEntry("doc.kml");
            if (entry == null) {
                throw new IllegalStateException("KMZ archive missing doc.kml");
            }
            try (InputStream is = zipFile.getInputStream(entry)) {
                return parseKmlStream(is);
            }
        }
    }

    private static List<RfzZone> parseKmlStream(InputStream is) throws Exception {
        XmlPullParser parser = Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        parser.setInput(is, "UTF-8");

        List<RfzZone> zones = new ArrayList<>(320);
        String currentFolderType = "RFZ";
        boolean inPlacemark = false;
        boolean inOuterBoundary = false;
        String currentDataName = null;

        String name = null;
        String desc = null;
        String zoneType = null;
        String effDate = null;
        String authority = null;
        List<GeoPoint[]> polygons = null;

        int index = 0;
        Map<String, Integer> nameCounts = new HashMap<>();
        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String tag = parser.getName();
                if ("Folder".equals(tag)) {
                    String fid = parser.getAttributeValue(null, "id");
                    if ("AZ_FOLDER".equals(fid)) {
                        currentFolderType = "AZ";
                    } else if ("RFZ_FOLDER".equals(fid)) {
                        currentFolderType = "RFZ";
                    }
                } else if ("Placemark".equals(tag)) {
                    inPlacemark = true;
                    inOuterBoundary = false;
                    currentDataName = null;
                    name = null;
                    desc = null;
                    zoneType = currentFolderType;
                    effDate = "";
                    authority = "";
                    polygons = new ArrayList<>(1);
                } else if (inPlacemark) {
                    if ("name".equals(tag)) {
                        name = parser.nextText().trim();
                    } else if ("description".equals(tag)) {
                        desc = parser.nextText().trim();
                    } else if ("Data".equals(tag)) {
                        currentDataName = parser.getAttributeValue(null, "name");
                    } else if ("value".equals(tag) && currentDataName != null) {
                        String val = parser.nextText().trim();
                        if ("type".equals(currentDataName) && !val.isEmpty()) {
                            zoneType = val;
                        } else if ("effectiveDateTime".equals(currentDataName)) {
                            effDate = val;
                        } else if ("description2".equals(currentDataName)) {
                            authority = val;
                        }
                    } else if ("outerBoundaryIs".equals(tag)) {
                        inOuterBoundary = true;
                    } else if ("coordinates".equals(tag) && inOuterBoundary && polygons != null) {
                        GeoPoint[] ring = parseCoordinates(parser.nextText());
                        if (ring.length >= 3) {
                            polygons.add(ring);
                        }
                    }
                }
            } else if (event == XmlPullParser.END_TAG) {
                String tag = parser.getName();
                if ("outerBoundaryIs".equals(tag)) {
                    inOuterBoundary = false;
                } else if ("Data".equals(tag)) {
                    currentDataName = null;
                } else if ("Placemark".equals(tag) && inPlacemark) {
                    if (polygons != null && !polygons.isEmpty()) {
                        index++;
                        String safeName = name == null ? ("zone-" + index) : name;
                        String baseKey = zoneType + "|" + safeName;
                        int dup = nameCounts.getOrDefault(baseKey, 0) + 1;
                        nameCounts.put(baseKey, dup);
                        String stableId = "hk-cad-" + sha256Hex((baseKey + "#" + dup).getBytes(StandardCharsets.UTF_8)).substring(0, 12);
                        zones.add(new RfzZone(
                                stableId,
                                name,
                                zoneType,
                                desc,
                                effDate,
                                authority,
                                polygons));
                    }
                    inPlacemark = false;
                }
            }
            event = parser.next();
        }

        Collections.sort(zones, Comparator.comparing(z -> z.name.toLowerCase(Locale.US)));
        return zones;
    }

    private static GeoPoint[] parseCoordinates(String text) {
        if (text == null || text.isEmpty()) return new GeoPoint[0];
        String[] tokens = text.trim().split("\\s+");
        List<GeoPoint> pts = new ArrayList<>(tokens.length);
        for (String tok : tokens) {
            if (tok.isEmpty()) continue;
            String[] parts = tok.split(",");
            if (parts.length < 2) continue;
            try {
                double lon = Double.parseDouble(parts[0]);
                double lat = Double.parseDouble(parts[1]);
                pts.add(new GeoPoint(lat, lon));
            } catch (NumberFormatException ignored) {
            }
        }
        return pts.toArray(new GeoPoint[0]);
    }

    private static byte[] httpGetBytes(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(45000);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "hk-cad-rfz-atak/" + BuildConfig.VERSION_NAME);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            try (InputStream is = conn.getInputStream();
                 ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
                return baos.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02x", b));
        }
        return sb.toString();
    }

    private static String todayHktString() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("Asia/Hong_Kong"));
        return sdf.format(new Date());
    }

    private static String nowHktTimestamp() {
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm 'HKT'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("Asia/Hong_Kong"));
        return sdf.format(new Date());
    }

    private void deliver(Callback callback, SyncResult result) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onResult(result));
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
