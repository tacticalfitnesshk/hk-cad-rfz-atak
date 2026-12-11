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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.atakmap.android.hkcadrfz.plugin.R;
import com.atakmap.android.hkcadrfz.plugin.data.RfzRepository;
import com.atakmap.android.hkcadrfz.plugin.map.RfzMapController;
import com.atakmap.android.hkcadrfz.plugin.model.RfzZone;

/**
 * Controls the HK CAD RFZ side panel UI inside ATAK.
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
    private final LinearLayout cardSelected;
    private final TextView tvSelectedName;
    private final TextView tvSelectedMeta;
    private final EditText etSearch;
    private final ListView lvZones;

    private final List<RfzZone> allZones = new ArrayList<>();
    private final List<RfzZone> filteredZones = new ArrayList<>();
    private final ArrayAdapter<RfzZone> adapter;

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
        cardSelected = rootView.findViewById(R.id.card_selected);
        tvSelectedName = rootView.findViewById(R.id.tv_selected_name);
        tvSelectedMeta = rootView.findViewById(R.id.tv_selected_meta);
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
                    t1.setText((zone.isAz() ? "[AZ] " : "[RFZ] ") + zone.name);
                    t1.setTextColor(zone.isAz() ? Color.parseColor("#FFB74D") : Color.parseColor("#FFFFFF"));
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

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { applyFilter(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        updateToggleButtons();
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
    }

    public void showSelectedZone(RfzZone zone) {
        if (zone == null) return;
        cardSelected.setVisibility(View.VISIBLE);
        tvSelectedName.setText((zone.isAz() ? "[AZ] " : "[RFZ] ") + zone.name);
        tvSelectedMeta.setText(zone.description);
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

    public void dispose() {
        allZones.clear();
        filteredZones.clear();
    }
}
