package com.atakmap.android.hkcadrfz.plugin.map;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;

import com.atakmap.android.drawing.mapItems.DrawingShape;
import com.atakmap.android.geofence.component.GeoFenceComponent;
import com.atakmap.android.geofence.component.GeoFenceReceiver;
import com.atakmap.android.geofence.data.GeoFence;
import com.atakmap.android.geofence.data.GeoFenceConstants;
import com.atakmap.android.geofence.data.GeoFenceDatabase;
import com.atakmap.android.geofence.monitor.GeoFenceManager;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.DefaultMapGroup;
import com.atakmap.android.maps.MapEvent;
import com.atakmap.android.maps.MapEventDispatcher;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.overlay.DefaultMapGroupOverlay;
import com.atakmap.coremap.log.Log;
import com.atakmap.coremap.maps.coords.GeoBounds;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.coremap.maps.coords.GeoPointMetaData;
import com.atakmap.map.CameraController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.atakmap.android.hkcadrfz.plugin.model.RfzZone;

/**
 * Renders HK CAD RFZ (red) and AZ (amber) polygons as native ATAK DrawingShapes
 * inside toggleable MapGroups and integrates every RFZ/AZ shape with ATAK's
 * built-in GeoFence monitoring & alerting system.
 */
public final class RfzMapController {

    private static final String TAG = "HkCadRfzMap";
    private static final String ROOT_GROUP_NAME = "HK CAD RFZ";
    private static final String RFZ_GROUP_NAME = "Restricted Flying Zones (RFZ)";
    private static final String AZ_GROUP_NAME = "Authorized Zones (AZ)";
    private static final String META_ZONE_ID = "hk_cad_rfz_zone_id";

    private static final String PREFS_NAME = "hk_cad_rfz_geofence_prefs";
    private static final String KEY_ALL_RFZ_GF = "all_rfz_geofenced";
    private static final String KEY_ARMED_ZONES = "armed_zone_ids";
    private static final String KEY_GF_TRIGGER = "gf_trigger";
    private static final String KEY_GF_MONITOR = "gf_monitor";

    private static final int RFZ_STROKE_COLOR = Color.argb(230, 255, 40, 40);
    private static final int RFZ_STROKE_ARMED_COLOR = Color.argb(255, 255, 23, 68);
    private static final int RFZ_FILL_COLOR = Color.argb(95, 255, 0, 0);
    private static final int RFZ_FILL_ARMED_COLOR = Color.argb(115, 255, 0, 40);
    private static final int AZ_STROKE_COLOR = Color.argb(230, 255, 175, 0);
    private static final int AZ_FILL_COLOR = Color.argb(95, 255, 170, 0);

    public interface ZoneClickListener {
        void onZoneClicked(RfzZone zone);
    }

    public interface GeofenceStateListener {
        void onGeofenceStateChanged();
    }

    private final MapView mapView;
    private final SharedPreferences prefs;
    private final ZoneClickListener listener;
    private volatile GeofenceStateListener geofenceStateListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final DefaultMapGroup rootGroup;
    private final DefaultMapGroup rfzGroup;
    private final DefaultMapGroup azGroup;
    private final DefaultMapGroupOverlay overlay;

    private final Map<String, RfzZone> zonesById = new HashMap<>();
    private final Map<String, List<DrawingShape>> shapesByZoneId = new HashMap<>();
    private final Map<String, String> zoneIdByShapeUid = new HashMap<>();

    private boolean rfzVisible = true;
    private boolean azVisible = true;
    private boolean allRfzGeofenced;
    private final Set<String> armedZoneIds = new HashSet<>();
    private GeoFence.Trigger geofenceTrigger;
    private GeoFence.MonitoredTypes monitoredTypes;
    private boolean suppressExternalListener = false;
    private boolean disposed = false;

    private final MapEventDispatcher.MapEventDispatchListener clickListener = this::handleItemClick;

    private final GeoFenceComponent.GeoFenceListener nativeGeoFenceListener =
            new GeoFenceComponent.GeoFenceListener() {
                @Override
                public void onFenceAdded(GeoFence fence, MapItem item) {
                    if (suppressExternalListener) return;
                    if (item != null && zoneIdByShapeUid.containsKey(item.getUID())) {
                        syncExternalFenceChange(item.getUID(), true);
                    }
                }

                @Override
                public void onFenceChanged(GeoFence fence, MapItem item) {
                    if (suppressExternalListener) return;
                    if (item != null && zoneIdByShapeUid.containsKey(item.getUID())) {
                        syncExternalFenceChange(item.getUID(), fence != null && fence.isTracking());
                    }
                }

                @Override
                public void onFenceRemoved(String uid) {
                    if (suppressExternalListener) return;
                    if (uid != null && zoneIdByShapeUid.containsKey(uid)) {
                        syncExternalFenceChange(uid, false);
                    }
                }
            };

    public RfzMapController(MapView mapView, ZoneClickListener listener) {
        this.mapView = mapView;
        this.listener = listener;
        this.prefs = mapView.getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        this.allRfzGeofenced = prefs.getBoolean(KEY_ALL_RFZ_GF, false);
        Set<String> savedArmed = prefs.getStringSet(KEY_ARMED_ZONES, null);
        if (savedArmed != null) {
            this.armedZoneIds.addAll(savedArmed);
        }
        this.geofenceTrigger = parseTrigger(prefs.getString(KEY_GF_TRIGGER, GeoFence.Trigger.Entry.name()));
        this.monitoredTypes = parseMonitoredTypes(prefs.getString(KEY_GF_MONITOR, GeoFence.MonitoredTypes.All.name()));

        this.rootGroup = new DefaultMapGroup(ROOT_GROUP_NAME);
        this.rootGroup.setVisible(true);

        this.rfzGroup = new DefaultMapGroup(RFZ_GROUP_NAME);
        this.rfzGroup.setVisible(true);
        this.rootGroup.addGroup(this.rfzGroup);

        this.azGroup = new DefaultMapGroup(AZ_GROUP_NAME);
        this.azGroup.setVisible(true);
        this.rootGroup.addGroup(this.azGroup);

        mapView.getRootGroup().addGroup(this.rootGroup);
        this.overlay = new DefaultMapGroupOverlay(mapView, this.rootGroup);
        mapView.getMapOverlayManager().addOverlay(this.overlay);

        mapView.getMapEventDispatcher().addMapEventListener(MapEvent.ITEM_CLICK, clickListener);

        GeoFenceComponent gfc = GeoFenceComponent.getInstance();
        if (gfc != null) {
            gfc.addGeoFenceChangedListener(nativeGeoFenceListener);
        }
    }

    public void setGeofenceStateListener(GeofenceStateListener listener) {
        this.geofenceStateListener = listener;
    }

    private void handleItemClick(MapEvent event) {
        if (disposed || event == null) return;
        MapItem item = event.getItem();
        if (item == null) return;
        String zoneId = item.getMetaString(META_ZONE_ID, null);
        if (zoneId == null) return;
        RfzZone zone = zonesById.get(zoneId);
        if (zone != null && listener != null) {
            mainHandler.post(() -> listener.onZoneClicked(zone));
        }
    }

    private void syncExternalFenceChange(String shapeUid, boolean armed) {
        mainHandler.post(() -> {
            if (disposed) return;
            String zoneId = zoneIdByShapeUid.get(shapeUid);
            if (zoneId == null) return;
            if (armed) {
                armedZoneIds.add(zoneId);
            } else {
                armedZoneIds.remove(zoneId);
                allRfzGeofenced = false;
            }
            persistGeofencePrefs();
            updateZoneVisualStyle(zoneId);
            notifyGeofenceStateChanged();
        });
    }

    public void renderZones(List<RfzZone> zones) {
        mainHandler.post(() -> {
            if (disposed) return;

            // Clean up previous geofence monitors for shapes being replaced
            clearExistingManagedMonitors();
            rfzGroup.clearItems();
            azGroup.clearItems();
            zonesById.clear();
            shapesByZoneId.clear();
            zoneIdByShapeUid.clear();

            if (zones == null) return;
            int renderedPolys = 0;
            for (RfzZone zone : zones) {
                zonesById.put(zone.id, zone);
                DefaultMapGroup targetGroup = zone.isAz() ? azGroup : rfzGroup;
                List<DrawingShape> zoneShapes = new ArrayList<>(zone.polygons.size());

                int partIdx = 0;
                for (GeoPoint[] ring : zone.polygons) {
                    if (ring == null || ring.length < 3) continue;
                    partIdx++;
                    String shapeUid = zone.id + "-p" + partIdx;
                    DrawingShape shape = new DrawingShape(mapView, targetGroup, shapeUid);
                    shape.setTitle(zone.name);
                    shape.setPoints(GeoPointMetaData.wrap(ring));
                    shape.setClosed(true);
                    shape.setMovable(false);
                    shape.setMetaBoolean("archive", false);
                    shape.setMetaBoolean("editable", false);
                    shape.setClickable(true);
                    shape.setZOrder(2.0);
                    shape.setMetaString(META_ZONE_ID, zone.id);
                    shape.setMetaString("remarks", zone.description);
                    shape.setVisible(zone.isAz() ? azVisible : rfzVisible);

                    boolean shouldArm = (!zone.isAz() && allRfzGeofenced) || armedZoneIds.contains(zone.id);
                    applyShapeStyle(shape, zone.isAz(), shouldArm);

                    targetGroup.addItem(shape);
                    zoneShapes.add(shape);
                    zoneIdByShapeUid.put(shapeUid, zone.id);
                    renderedPolys++;
                }
                shapesByZoneId.put(zone.id, zoneShapes);
            }

            // Re-apply persisted geofence state onto the newly rendered DrawingShapes
            int armedCount = 0;
            for (RfzZone zone : zones) {
                boolean shouldArm = (!zone.isAz() && allRfzGeofenced) || armedZoneIds.contains(zone.id);
                if (shouldArm) {
                    applyGeoFenceToZoneInternal(zone.id, true);
                    armedCount++;
                }
            }

            Log.i(TAG, "Rendered " + renderedPolys + " DrawingShapes across " + zones.size()
                    + " HK CAD zones (active geofences: " + armedCount + ")");
            notifyGeofenceStateChanged();
        });
    }

    public boolean isAllRfzGeofenced() {
        return allRfzGeofenced;
    }

    public boolean isZoneGeofenced(String zoneId) {
        if (zoneId == null) return false;
        if (armedZoneIds.contains(zoneId)) return true;
        RfzZone z = zonesById.get(zoneId);
        if (z != null && !z.isAz() && allRfzGeofenced) return true;
        GeoFenceComponent gfc = GeoFenceComponent.getInstance();
        List<DrawingShape> shapes = shapesByZoneId.get(zoneId);
        if (gfc != null && gfc.getDatabase() != null && shapes != null) {
            for (DrawingShape s : shapes) {
                if (gfc.getDatabase().hasFence(s.getUID())) {
                    return true;
                }
            }
        }
        return false;
    }

    public int getActiveGeofenceZoneCount() {
        int count = 0;
        for (String zoneId : zonesById.keySet()) {
            if (isZoneGeofenced(zoneId)) {
                count++;
            }
        }
        return count;
    }

    public int getRfzZoneCount() {
        int count = 0;
        for (RfzZone z : zonesById.values()) {
            if (!z.isAz()) count++;
        }
        return count;
    }

    public GeoFence.Trigger getGeofenceTrigger() {
        return geofenceTrigger;
    }

    public GeoFence.MonitoredTypes getMonitoredTypes() {
        return monitoredTypes;
    }

    /**
     * Arms or disarms ALL RFZ DrawingShapes as native ATAK GeoFences in one tap.
     */
    public void setAllRfzGeofenced(boolean enabled) {
        mainHandler.post(() -> {
            if (disposed) return;
            allRfzGeofenced = enabled;
            for (RfzZone zone : zonesById.values()) {
                if (zone.isAz()) continue;
                if (enabled) {
                    armedZoneIds.add(zone.id);
                } else {
                    armedZoneIds.remove(zone.id);
                }
                applyGeoFenceToZoneInternal(zone.id, enabled);
            }
            persistGeofencePrefs();
            Log.i(TAG, "Bulk RFZ GeoFence toggled -> " + (enabled ? "ON" : "OFF")
                    + " (" + getActiveGeofenceZoneCount() + " active zones)");
            notifyGeofenceStateChanged();
        });
    }

    /**
     * Arms or disarms a single RFZ or AZ zone as a native ATAK GeoFence.
     */
    public void setZoneGeofenced(RfzZone zone, boolean enabled) {
        if (zone == null) return;
        mainHandler.post(() -> {
            if (disposed) return;
            if (enabled) {
                armedZoneIds.add(zone.id);
            } else {
                armedZoneIds.remove(zone.id);
                if (!zone.isAz()) {
                    allRfzGeofenced = false;
                }
            }
            applyGeoFenceToZoneInternal(zone.id, enabled);
            persistGeofencePrefs();
            notifyGeofenceStateChanged();
        });
    }

    /**
     * Cycles Trigger mode (Entry -> Both -> Exit) and updates all currently armed RFZ geofences.
     */
    public GeoFence.Trigger cycleTrigger() {
        if (geofenceTrigger == GeoFence.Trigger.Entry) {
            geofenceTrigger = GeoFence.Trigger.Both;
        } else if (geofenceTrigger == GeoFence.Trigger.Both) {
            geofenceTrigger = GeoFence.Trigger.Exit;
        } else {
            geofenceTrigger = GeoFence.Trigger.Entry;
        }
        persistGeofencePrefs();
        reapplyAllArmedGeofences();
        return geofenceTrigger;
    }

    /**
     * Cycles MonitoredTypes (All -> TAKUsers -> Friendly -> Hostile) and updates all armed geofences.
     */
    public GeoFence.MonitoredTypes cycleMonitoredTypes() {
        if (monitoredTypes == GeoFence.MonitoredTypes.All) {
            monitoredTypes = GeoFence.MonitoredTypes.TAKUsers;
        } else if (monitoredTypes == GeoFence.MonitoredTypes.TAKUsers) {
            monitoredTypes = GeoFence.MonitoredTypes.Friendly;
        } else if (monitoredTypes == GeoFence.MonitoredTypes.Friendly) {
            monitoredTypes = GeoFence.MonitoredTypes.Hostile;
        } else {
            monitoredTypes = GeoFence.MonitoredTypes.All;
        }
        persistGeofencePrefs();
        reapplyAllArmedGeofences();
        return monitoredTypes;
    }

    /**
     * Opens ATAK's native GeoFence configuration dialog (including elevation MSL limits)
     * for the first DrawingShape of the selected zone.
     */
    public void openNativeGeofenceDialog(RfzZone zone) {
        if (disposed || zone == null) return;
        List<DrawingShape> shapes = shapesByZoneId.get(zone.id);
        if (shapes == null || shapes.isEmpty()) return;
        String uid = shapes.get(0).getUID();
        Intent editIntent = new Intent(GeoFenceReceiver.EDIT);
        editIntent.putExtra("uid", uid);
        AtakBroadcast.getInstance().sendBroadcast(editIntent);
    }

    private void reapplyAllArmedGeofences() {
        mainHandler.post(() -> {
            if (disposed) return;
            for (String zoneId : new ArrayList<>(zonesById.keySet())) {
                if (isZoneGeofenced(zoneId)) {
                    applyGeoFenceToZoneInternal(zoneId, true);
                }
            }
            notifyGeofenceStateChanged();
        });
    }

    private void applyGeoFenceToZoneInternal(String zoneId, boolean enabled) {
        RfzZone zone = zonesById.get(zoneId);
        List<DrawingShape> shapes = shapesByZoneId.get(zoneId);
        if (zone == null || shapes == null || shapes.isEmpty()) return;

        GeoFenceComponent gfc = GeoFenceComponent.getInstance();
        GeoFenceDatabase db = gfc != null ? gfc.getDatabase() : null;
        GeoFenceManager mgr = gfc != null ? gfc.getManager() : null;

        suppressExternalListener = true;
        try {
            for (DrawingShape shape : shapes) {
                applyShapeStyle(shape, zone.isAz(), enabled);
                if (gfc == null) continue;
                if (enabled) {
                    // GEO_FENCE_IMPORTED tells ATAK's InitGeoFenceTask to arm silently without modal dialogs
                    shape.setMetaBoolean(GeoFenceConstants.GEO_FENCE_IMPORTED, true);
                    GeoFence fence = new GeoFence(
                            shape,
                            true,
                            geofenceTrigger,
                            monitoredTypes,
                            GeoFence.DEFAULT_ENTRY_RADIUS_KM);
                    gfc.dispatch(fence, shape);
                } else {
                    String uid = shape.getUID();
                    if (mgr != null) {
                        mgr.deleteMonitor(uid);
                    }
                    if (db != null) {
                        db.remove(uid);
                    }
                    gfc.dispatchGeoFenceRemoved(uid);
                    GeoFence.clearGeofenceState(mapView, shape);
                }
            }
        } finally {
            suppressExternalListener = false;
        }
    }

    private void clearExistingManagedMonitors() {
        GeoFenceComponent gfc = GeoFenceComponent.getInstance();
        if (gfc == null) return;
        GeoFenceDatabase db = gfc.getDatabase();
        GeoFenceManager mgr = gfc.getManager();
        for (String shapeUid : zoneIdByShapeUid.keySet()) {
            if (mgr != null) {
                mgr.deleteMonitor(shapeUid);
            }
            if (db != null) {
                db.remove(shapeUid);
            }
        }
    }

    private void updateZoneVisualStyle(String zoneId) {
        RfzZone zone = zonesById.get(zoneId);
        List<DrawingShape> shapes = shapesByZoneId.get(zoneId);
        if (zone == null || shapes == null) return;
        boolean armed = isZoneGeofenced(zoneId);
        for (DrawingShape shape : shapes) {
            applyShapeStyle(shape, zone.isAz(), armed);
        }
    }

    private static void applyShapeStyle(DrawingShape shape, boolean isAz, boolean armed) {
        if (isAz) {
            shape.setStrokeColor(AZ_STROKE_COLOR);
            shape.setFillColor(AZ_FILL_COLOR);
            shape.setStrokeWeight(armed ? 3.8 : 2.5);
        } else {
            shape.setStrokeColor(armed ? RFZ_STROKE_ARMED_COLOR : RFZ_STROKE_COLOR);
            shape.setFillColor(armed ? RFZ_FILL_ARMED_COLOR : RFZ_FILL_COLOR);
            shape.setStrokeWeight(armed ? 3.8 : 2.5);
        }
    }

    private void persistGeofencePrefs() {
        prefs.edit()
                .putBoolean(KEY_ALL_RFZ_GF, allRfzGeofenced)
                .putStringSet(KEY_ARMED_ZONES, new HashSet<>(armedZoneIds))
                .putString(KEY_GF_TRIGGER, geofenceTrigger.name())
                .putString(KEY_GF_MONITOR, monitoredTypes.name())
                .apply();
    }

    private void notifyGeofenceStateChanged() {
        GeofenceStateListener cb = geofenceStateListener;
        if (cb != null) {
            mainHandler.post(cb::onGeofenceStateChanged);
        }
    }

    private static GeoFence.Trigger parseTrigger(String name) {
        try {
            return GeoFence.Trigger.valueOf(name);
        } catch (Exception e) {
            return GeoFence.Trigger.Entry;
        }
    }

    private static GeoFence.MonitoredTypes parseMonitoredTypes(String name) {
        try {
            return GeoFence.MonitoredTypes.valueOf(name);
        } catch (Exception e) {
            return GeoFence.MonitoredTypes.All;
        }
    }

    public boolean isRfzVisible() {
        return rfzVisible;
    }

    public boolean isAzVisible() {
        return azVisible;
    }

    public void setRfzVisible(boolean visible) {
        this.rfzVisible = visible;
        mainHandler.post(() -> {
            if (!disposed) {
                rfzGroup.setVisible(visible);
                for (MapItem item : rfzGroup.getItems()) {
                    item.setVisible(visible);
                }
            }
        });
    }

    public void setAzVisible(boolean visible) {
        this.azVisible = visible;
        mainHandler.post(() -> {
            if (!disposed) {
                azGroup.setVisible(visible);
                for (MapItem item : azGroup.getItems()) {
                    item.setVisible(visible);
                }
            }
        });
    }

    public void zoomToZone(RfzZone zone) {
        if (disposed || zone == null || zone.bounds == null) return;
        mainHandler.post(() -> {
            GeoBounds b = zone.bounds;
            double latSpan = Math.max(0.015, (b.getNorth() - b.getSouth()) * 1.6);
            double lonSpan = Math.max(0.015, (b.getEast() - b.getWest()) * 1.6);
            GeoPoint center = b.getCenter(null);
            double maxMeters = Math.max(latSpan * 111_000.0, lonSpan * 102_000.0);
            double gsd = Math.max(2.0, maxMeters / Math.max(300.0, mapView.getWidth() * 0.6));
            CameraController.Programmatic.panTo(mapView.getRenderer3(), center, true);
            CameraController.Programmatic.zoomTo(mapView.getRenderer3(), gsd, true);
        });
    }

    public void zoomToHongKong() {
        if (disposed) return;
        mainHandler.post(() -> {
            GeoPoint hkCenter = new GeoPoint(22.33, 114.17);
            double gsd = Math.max(15.0, 52_000.0 / Math.max(400.0, mapView.getWidth() * 0.65));
            CameraController.Programmatic.panTo(mapView.getRenderer3(), hkCenter, true);
            CameraController.Programmatic.zoomTo(mapView.getRenderer3(), gsd, true);
        });
    }

    public void dispose() {
        disposed = true;
        GeoFenceComponent gfc = GeoFenceComponent.getInstance();
        if (gfc != null) {
            gfc.removeGeoFenceChangedListener(nativeGeoFenceListener);
        }
        clearExistingManagedMonitors();
        mapView.getMapEventDispatcher().removeMapEventListener(MapEvent.ITEM_CLICK, clickListener);
        mapView.getMapOverlayManager().removeOverlay(overlay);
        rfzGroup.clearItems();
        azGroup.clearItems();
        mapView.getRootGroup().removeGroup(rootGroup);
        zonesById.clear();
        shapesByZoneId.clear();
        zoneIdByShapeUid.clear();
    }
}
