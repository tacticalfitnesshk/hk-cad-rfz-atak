package com.atakmap.android.hkcadrfz.plugin;

import android.content.Context;

import com.atak.plugins.impl.PluginContextProvider;
import com.atakmap.android.maps.MapView;
import com.atakmap.coremap.log.Log;

import gov.tak.api.plugin.IPlugin;
import gov.tak.api.plugin.IServiceController;
import gov.tak.api.ui.IHostUIService;
import gov.tak.api.ui.Pane;
import gov.tak.api.ui.PaneBuilder;
import gov.tak.api.ui.ToolbarItem;
import gov.tak.api.ui.ToolbarItemAdapter;
import gov.tak.platform.marshal.MarshalManager;

import com.atakmap.android.hkcadrfz.plugin.R;
import com.atakmap.android.hkcadrfz.plugin.data.RfzRepository;
import com.atakmap.android.hkcadrfz.plugin.map.RfzMapController;
import com.atakmap.android.hkcadrfz.plugin.ui.RfzPaneController;

/**
 * ATAK-CIV 5.7.0 IPlugin entry point for Hong Kong CAD Daily RFZ & AZ overlay.
 */
public class RfzPlugin implements IPlugin {

    private static final String TAG = "HkCadRfzPlugin";

    private Context pluginContext;
    private IHostUIService uiService;
    private ToolbarItem toolbarItem;
    private Pane mainPane;

    private RfzRepository repository;
    private RfzMapController mapController;
    private RfzPaneController paneController;

    public RfzPlugin(IServiceController serviceController) {
        final PluginContextProvider ctxProvider =
                serviceController.getService(PluginContextProvider.class);
        if (ctxProvider != null) {
            pluginContext = ctxProvider.getPluginContext();
            pluginContext.setTheme(R.style.ATAKPluginTheme);
        }

        uiService = serviceController.getService(IHostUIService.class);

        if (pluginContext != null) {
            toolbarItem = new ToolbarItem.Builder(
                    pluginContext.getString(R.string.app_name),
                    MarshalManager.marshal(
                            pluginContext.getResources().getDrawable(R.drawable.ic_rfz, pluginContext.getTheme()),
                            android.graphics.drawable.Drawable.class,
                            gov.tak.api.commons.graphics.Bitmap.class))
                    .setListener(new ToolbarItemAdapter() {
                        @Override
                        public void onClick(ToolbarItem item) {
                            showMainPane();
                        }
                    })
                    .setIdentifier(pluginContext.getPackageName())
                    .build();
        }
    }

    @Override
    public void onStart() {
        if (pluginContext == null) {
            Log.e(TAG, "PluginContext unavailable; cannot start HK CAD RFZ plugin");
            return;
        }

        if (uiService != null && toolbarItem != null) {
            uiService.addToolbarItem(toolbarItem);
        }

        repository = new RfzRepository(pluginContext);

        MapView mapView = MapView.getMapView();
        if (mapView != null) {
            mapController = new RfzMapController(mapView, zone -> {
                showMainPane();
                if (paneController != null) {
                    paneController.showSelectedZone(zone);
                }
            });
        }

        // Load cached KMZ immediately and fetch today's latest KMZ from GitHub
        repository.loadCachedAndSync(false, result -> {
            if (mapController != null && paneController == null) {
                mapController.renderZones(result.zones);
            }
            if (paneController != null) {
                paneController.onSyncResult(result);
            }
        });
    }

    @Override
    public void onStop() {
        if (uiService != null) {
            if (mainPane != null && uiService.isPaneVisible(mainPane)) {
                uiService.closePane(mainPane);
            }
            if (toolbarItem != null) {
                uiService.removeToolbarItem(toolbarItem);
            }
        }
        if (paneController != null) {
            paneController.dispose();
            paneController = null;
        }
        if (mapController != null) {
            mapController.dispose();
            mapController = null;
        }
        if (repository != null) {
            repository.shutdown();
            repository = null;
        }
        mainPane = null;
    }

    private void showMainPane() {
        if (uiService == null || pluginContext == null || repository == null || mapController == null) {
            return;
        }
        if (mainPane == null) {
            paneController = new RfzPaneController(pluginContext, repository, mapController);
            mainPane = new PaneBuilder(paneController.getRootView())
                    .setMetaValue(Pane.RELATIVE_LOCATION, Pane.Location.Default)
                    .setMetaValue(Pane.PREFERRED_WIDTH_RATIO, 0.42D)
                    .setMetaValue(Pane.PREFERRED_HEIGHT_RATIO, 0.55D)
                    .build();
        }
        if (!uiService.isPaneVisible(mainPane)) {
            uiService.showPane(mainPane, null);
        }
    }
}
