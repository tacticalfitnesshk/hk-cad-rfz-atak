package com.atakmap.android.hkcadrfz.plugin.ui;

import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.atak.plugins.impl.PluginLayoutInflater;
import com.atakmap.android.geofence.data.GeoFence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.atakmap.android.hkcadrfz.plugin.R;
import com.atakmap.android.hkcadrfz.plugin.data.RfzRepository;
import com.atakmap.android.hkcadrfz.plugin.map.RfzMapController;
import com.atakmap.android.hkcadrfz.plugin.model.RfzZone;

/**
 * Controls the HK CAD RFZ side panel UI inside ATAK, including bulk and per-zone
 * native ATAK GeoFence toggles.
 */
public final class RfzPaneController {

    private final View rootView;
    private final RfzRepository repository;
    private final RfzMapController mapController;

    private final TextView tvZoneBadge;
    private final TextView tvStatus;
    private final Button btnToggleRfz;
    private final Button btnToggleAz;
    private final Button btnFitHk;
    private final Button btnRefresh;
    private final Button btnGeofenceAll;
    private final Button btnGfTrigger;
    private final Button btnGfMonitor;
    private final LinearLayout cardSelected;
    private final TextView tvSelectedName;
    private final TextView tvSelectedMeta;
    private final Button btnSelectedGeofence;
    private final Button btnSelectedGfSettings;
    private final EditText etSearch;
    private final ListView lvZones;

    private final List<RfzZone> allZones = new ArrayList<>();
    private final List<RfzZone> filteredZones = new ArrayList<>();
    private final ArrayAdapter<RfzZone> adapter;
    private RfzZone selectedZone;

    public RfzPaneController(
            Context pluginContext,
            RfzRepository repository,
            RfzMapController mapController) {
        this.repository = repository;
        this.mapController = mapController;
        this.rootView = PluginLayoutInflater.inflate(pluginContext, R.layout.rfz_panel, null);

        tvZoneBadge = rootView.findViewById(R.id.tv_zone_badge);
        tvStatus = rootView.findViewById(R.id.tv_status);
        btnToggleRfz = rootView.findViewById(R.id.btn_toggle_rfz);
        btnToggleAz = rootView.findViewById(R.id.btn_toggle_az);
        btnFitHk = rootView.findViewById(R.id.btn_fit_hk);
        btnRefresh = rootView.findViewById(R.id.btn_refresh);
        btnGeofenceAll = rootView.findViewById(R.id.btn_geofence_all);
        btnGfTrigger = rootView.findViewById(R.id.btn_gf_trigger);
        btnGfMonitor = rootView.findViewById(R.id.btn_gf_monitor);
        cardSelected = rootView.findViewById(R.id.card_selected);
        tvSelectedName = rootView.findViewById(R.id.tv_selected_name);
        tvSelectedMeta = rootView.findViewById(R.id.tv_selected_meta);
        btnSelectedGeofence = rootView.findViewById(R.id.btn_selected_geofence);
        btnSelectedGfSettings = rootView.findViewById(R.id.btn_selected_gf_settings);
        etSearch = rootView.findViewById(R.id.et_search);
        lvZones = rootView.findViewById(R.id.lv_zones);

        adapter = new ArrayAdapter<RfzZone>(pluginContext, android.R.layout.simple_list_item_2, android.R.id.text1, filteredZones) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View row = super.getView(position, convertView, parent);
                RfzZone zone = getItem(position);
                TextView t1 = row.findViewById(android.R.id.text1);
                TextView t2 = row.findViewById(android.R.id.text2);
                if (zone != null) {
                    boolean gfArmed = mapController.isZoneGeofenced(zone.id);
                    String prefix = (zone.isAz() ? "[AZ] " : "[RFZ] ") + (gfArmed ? "[GF] " : "");
                    t1.setText(prefix + zone.name);
                    if (gfArmed) {
                        t1.setTextColor(Color.parseColor("#FF8A80"));
                    } else {
                        t1.setTextColor(zone.isAz() ? Color.parseColor("#FFB74D") : Color.parseColor("#FFFFFF"));
                    }
                    t1.setTextSize(13f);
                    String sub = !zone.effectiveDateTime.isEmpty() ? zone.effectiveDateTime : zone.authority;
                    t2.setText(sub);
                    t2.setTextColor(Color.parseColor("#94A3B8"));
                    t2.setTextSize(11f);
                }
                row.setBackgroundColor(Color.parseColor("#161D26"));
                return row;
            }
        };
        lvZones.setAdapter(adapter);

        lvZones.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < filteredZones.size()) {
                RfzZone zone = filteredZones.get(position);
                showSelectedZone(zone);
                mapController.zoomToZone(zone);
            }
        });

        btnToggleRfz.setOnClickListener(v -> {
            boolean next = !mapController.isRfzVisible();
            mapController.setRfzVisible(next);
            updateToggleButtons();
        });

        btnToggleAz.setOnClickListener(v -> {
            boolean next = !mapController.isAzVisible();
            mapController.setAzVisible(next);
            updateToggleButtons();
        });

        btnFitHk.setOnClickListener(v -> mapController.zoomToHongKong());

        btnRefresh.setOnClickListener(v -> {
            btnRefresh.setEnabled(false);
            tvStatus.setText("Refreshing from GitHub...");
            tvStatus.setTextColor(Color.parseColor("#FFC107"));
            repository.loadCachedAndSync(true, result -> {
                btnRefresh.setEnabled(true);
                onSyncResult(result);
            });
        });

        btnGeofenceAll.setOnClickListener(v -> {
            boolean next = !mapController.isAllRfzGeofenced();
            mapController.setAllRfzGeofenced(next);
            updateGeofenceControls();
        });

        btnGfTrigger.setOnClickListener(v -> {
            mapController.cycleTrigger();
            updateGeofenceControls();
        });

        btnGfMonitor.setOnClickListener(v -> {
            mapController.cycleMonitoredTypes();
            updateGeofenceControls();
        });

        btnSelectedGeofence.setOnClickListener(v -> {
            if (selectedZone == null) return;
            boolean next = !mapController.isZoneGeofenced(selectedZone.id);
            mapController.setZoneGeofenced(selectedZone, next);
            updateGeofenceControls();
        });

        btnSelectedGfSettings.setOnClickListener(v -> {
            if (selectedZone != null) {
                mapController.openNativeGeofenceDialog(selectedZone);
            }
        });

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { applyFilter(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        mapController.setGeofenceStateListener(this::updateGeofenceControls);

        updateToggleButtons();
        updateGeofenceControls();
        if (repository.getLatestResult() != null) {
            onSyncResult(repository.getLatestResult());
        }
    }

    public View getRootView() {
        return rootView;
    }

    public void onSyncResult(RfzRepository.SyncResult result) {
        if (result == null) return;
        tvZoneBadge.setText("RFZ: " + result.rfzCount + " | AZ: " + result.azCount);
        tvStatus.setText(result.message);
        tvStatus.setTextColor(result.ok ? Color.parseColor("#8BC34A") : Color.parseColor("#FF6B6B"));

        allZones.clear();
        allZones.addAll(result.zones);
        applyFilter();
        mapController.renderZones(result.zones);
        updateGeofenceControls();
    }

    public void showSelectedZone(RfzZone zone) {
        if (zone == null) return;
        selectedZone = zone;
        cardSelected.setVisibility(View.VISIBLE);
        tvSelectedName.setText((zone.isAz() ? "[AZ] " : "[RFZ] ") + zone.name);
        tvSelectedMeta.setText(zone.description);
        updateSelectedZoneGeofenceButton();
    }

    private void applyFilter() {
        String q = etSearch.getText() == null ? "" : etSearch.getText().toString().trim().toLowerCase(Locale.US);
        filteredZones.clear();
        for (RfzZone z : allZones) {
            if (q.isEmpty()
                    || z.name.toLowerCase(Locale.US).contains(q)
                    || z.authority.toLowerCase(Locale.US).contains(q)
                    || z.description.toLowerCase(Locale.US).contains(q)) {
                filteredZones.add(z);
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void updateToggleButtons() {
        boolean rfzOn = mapController.isRfzVisible();
        btnToggleRfz.setText(rfzOn ? "RFZ: ON" : "RFZ: OFF");
        btnToggleRfz.setBackgroundColor(Color.parseColor(rfzOn ? "#B71C1C" : "#334155"));

        boolean azOn = mapController.isAzVisible();
        btnToggleAz.setText(azOn ? "AZ: ON" : "AZ: OFF");
        btnToggleAz.setBackgroundColor(Color.parseColor(azOn ? "#B26A00" : "#334155"));
    }

    private void updateGeofenceControls() {
        int active = mapController.getActiveGeofenceZoneCount();
        boolean allOn = mapController.isAllRfzGeofenced();
        if (allOn) {
            btnGeofenceAll.setText("Geofence RFZ: ON (" + active + ")");
            btnGeofenceAll.setBackgroundColor(Color.parseColor("#D81B60"));
        } else if (active > 0) {
            btnGeofenceAll.setText("Geofence RFZ: " + active + " ON");
            btnGeofenceAll.setBackgroundColor(Color.parseColor("#AD1457"));
        } else {
            btnGeofenceAll.setText("Geofence RFZ: OFF");
            btnGeofenceAll.setBackgroundColor(Color.parseColor("#334155"));
        }

        GeoFence.Trigger trig = mapController.getGeofenceTrigger();
        btnGfTrigger.setText("Trig: " + trig.name());

        GeoFence.MonitoredTypes mon = mapController.getMonitoredTypes();
        String monLabel = mon == GeoFence.MonitoredTypes.TAKUsers ? "TAK" : mon.name();
        btnGfMonitor.setText("Watch: " + monLabel);

        updateSelectedZoneGeofenceButton();
        adapter.notifyDataSetChanged();
    }

    private void updateSelectedZoneGeofenceButton() {
        if (selectedZone == null) return;
        boolean armed = mapController.isZoneGeofenced(selectedZone.id);
        btnSelectedGeofence.setText(armed ? "Zone Geofence: ON" : "Zone Geofence: OFF");
        btnSelectedGeofence.setBackgroundColor(Color.parseColor(armed ? "#D81B60" : "#334155"));
    }

    public void dispose() {
        mapController.setGeofenceStateListener(null);
        allZones.clear();
        filteredZones.clear();
    }
}
