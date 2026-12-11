package com.atakmap.android.hkcadrfz.plugin.model;

import com.atakmap.coremap.maps.coords.GeoBounds;
import com.atakmap.coremap.maps.coords.GeoPoint;

import java.util.Collections;
import java.util.List;

/**
 * Immutable model representing a single Hong Kong CAD eSUA RFZ or AZ zone parsed from KML/KMZ.
 */
public final class RfzZone {

    public final String id;
    public final String name;
    public final String zoneType; // "RFZ" or "AZ"
    public final String description;
    public final String effectiveDateTime;
    public final String authority;
    public final List<GeoPoint[]> polygons;
    public final GeoBounds bounds;

    public RfzZone(
            String id,
            String name,
            String zoneType,
            String description,
            String effectiveDateTime,
            String authority,
            List<GeoPoint[]> polygons) {
        this.id = id;
        this.name = name == null || name.isEmpty() ? (zoneType + " Zone") : name;
        this.zoneType = zoneType == null ? "RFZ" : zoneType;
        this.description = description == null ? "" : description;
        this.effectiveDateTime = effectiveDateTime == null ? "" : effectiveDateTime;
        this.authority = authority == null ? "" : authority;
        this.polygons = polygons == null ? Collections.emptyList() : Collections.unmodifiableList(polygons);
        this.bounds = computeBounds(this.polygons);
    }

    public boolean isAz() {
        return "AZ".equalsIgnoreCase(zoneType);
    }

    private static GeoBounds computeBounds(List<GeoPoint[]> polys) {
        double minLat = 90.0;
        double maxLat = -90.0;
        double minLon = 180.0;
        double maxLon = -180.0;
        boolean any = false;
        for (GeoPoint[] ring : polys) {
            if (ring == null) continue;
            for (GeoPoint pt : ring) {
                if (pt == null || !pt.isValid()) continue;
                any = true;
                minLat = Math.min(minLat, pt.getLatitude());
                maxLat = Math.max(maxLat, pt.getLatitude());
                minLon = Math.min(minLon, pt.getLongitude());
                maxLon = Math.max(maxLon, pt.getLongitude());
            }
        }
        if (!any) {
            return new GeoBounds(22.15, 113.82, 22.57, 114.45);
        }
        return new GeoBounds(minLat, minLon, maxLat, maxLon);
    }
}
