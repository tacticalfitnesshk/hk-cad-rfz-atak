package com.atakmap.android.hkcadrfz.plugin.map;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;

import com.atakmap.android.maps.DefaultMapGroup;
import com.atakmap.android.maps.MapEvent;
import com.atakmap.android.maps.MapEventDispatcher;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Polyline;
import com.atakmap.android.overlay.DefaultMapGroupOverlay;
import com.atakmap.coremap.log.Log;
import com.atakmap.coremap.maps.coords.GeoBounds;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.coremap.maps.coords.GeoPointMetaData;
import com.atakmap.map.CameraController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.atakmap.android.hkcadrfz.plugin.model.RfzZone;

/**
 * Renders HK CAD RFZ (red) and AZ (amber) polygons onto ATAK's MapView inside
 * toggleable MapGroups registered with Overlay Manager.
 */
public final class RfzMapController {

    private static final String TAG = "HkCadRfzMap";
    private static final String ROOT_GROUP_NAME = "HK CAD RFZ";
    private static final String RFZ_GROUP_NAME = "Restricted Flying Zones (RFZ)";
    private static final String AZ_GROUP_NAME = "Authorized Zones (AZ)";
    private static final String META_ZONE_ID = "hk_cad_rfz_zone_id";

    private static final int RFZ_STROKE_COLOR = Color.argb(230, 255, 40, 40);
    private static final int RFZ_FILL_COLOR = Color.argb(95, 255, 0, 0);
    private static final int AZ_STROKE_COLOR = Color.argb(230, 255, 175, 0);
    private static final int AZ_FILL_COLOR = Color.argb(95, 255, 170, 0);

    public interface ZoneClickListener {
        void onZoneClicked(RfzZone zone);
    }

    private final MapView mapView;
    private final ZoneClickListener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final DefaultMapGroup rootGroup;
    private final DefaultMapGroup rfzGroup;
    private final DefaultMapGroup azGroup;
    private final DefaultMapGroupOverlay overlay;

    private final Map<String, RfzZone> zonesById = new HashMap<>();
    private boolean rfzVisible = true;
    private boolean azVisible = true;
    private boolean disposed = false;

    private final MapEventDispatcher.MapEventDispatchListener clickListener = this::handleItemClick;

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

    public RfzMapController(MapView mapView, ZoneClickListener listener) {
        this.mapView = mapView;
        this.listener = listener;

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
    }

    public void renderZones(List<RfzZone> zones) {
        mainHandler.post(() -> {
            if (disposed) return;
            rfzGroup.clearItems();
            azGroup.clearItems();
            zonesById.clear();

            if (zones == null) return;
            int renderedPolys = 0;
            for (RfzZone zone : zones) {
                zonesById.put(zone.id, zone);
                DefaultMapGroup targetGroup = zone.isAz() ? azGroup : rfzGroup;
                int strokeColor = zone.isAz() ? AZ_STROKE_COLOR : RFZ_STROKE_COLOR;
                int fillColor = zone.isAz() ? AZ_FILL_COLOR : RFZ_FILL_COLOR;

                int partIdx = 0;
                for (GeoPoint[] ring : zone.polygons) {
                    if (ring == null || ring.length < 3) continue;
                    partIdx++;
                    Polyline poly = new Polyline(zone.id + "-p" + partIdx);
                    poly.setTitle(zone.name);
                    poly.setPoints(GeoPointMetaData.wrap(ring));
                    poly.setStyle(Polyline.STYLE_CLOSED_MASK | Polyline.STYLE_FILLED_MASK);
                    poly.setStrokeColor(strokeColor);
                    poly.setFillColor(fillColor);
                    poly.setStrokeWeight(2.5);
                    poly.setClickable(true);
                    poly.setZOrder(2.0);
                    poly.setMetaString(META_ZONE_ID, zone.id);
                    poly.setMetaString("remarks", zone.description);
                    poly.setVisible(zone.isAz() ? azVisible : rfzVisible);
                    targetGroup.addItem(poly);
                    renderedPolys++;
                }
            }
            Log.i(TAG, "Rendered " + renderedPolys + " polygons across " + zones.size() + " HK CAD zones");
        });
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
        mapView.getMapEventDispatcher().removeMapEventListener(MapEvent.ITEM_CLICK, clickListener);
        mapView.getMapOverlayManager().removeOverlay(overlay);
        rfzGroup.clearItems();
        azGroup.clearItems();
        mapView.getRootGroup().removeGroup(rootGroup);
        zonesById.clear();
    }
}
