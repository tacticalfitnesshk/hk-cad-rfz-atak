package hk.cad.rfz.atak

import android.content.Context
import android.content.Intent
import com.atakmap.android.dropdown.DropDownMapComponent
import com.atakmap.android.ipc.AtakBroadcast.DocumentedIntentFilter
import com.atakmap.android.maps.MapView
import com.atakmap.coremap.log.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Core ATAK MapComponent managing offline-first loading and daily automatic sync
 * of Hong Kong CAD eSUA RFZ/AZ zones.
 */
class RfzMapComponent : DropDownMapComponent() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repository: RfzRepository
    private lateinit var dropDownReceiver: RfzDropDownReceiver

    override fun onCreate(context: Context, intent: Intent, view: MapView) {
        context.setTheme(com.atakmap.app.R.style.ATAKPluginTheme)
        super.onCreate(context, intent, view)

        repository = RfzRepository(context)
        dropDownReceiver = RfzDropDownReceiver(view, context, repository, scope)

        val filter = DocumentedIntentFilter().apply {
            addAction(RfzDropDownReceiver.SHOW_PLUGIN, "Open HK CAD RFZ status and refresh panel")
        }
        registerDropDownReceiver(dropDownReceiver, filter)

        // 1. Offline-first: immediately load locally cached KMZ if present
        if (repository.hasCachedKmz()) {
            Log.d(TAG, "Importing cached HK CAD RFZ KMZ on startup")
            repository.importCachedKmzIntoAtak()
        }

        // 2. Auto-sync if no cache exists or cached date is stale
        if (repository.isSyncRecommended()) {
            scope.launch {
                val result = repository.syncNow(forceDownload = false)
                Log.i(TAG, "Startup RFZ sync completed: ${result.message}")
                dropDownReceiver.notifyStateChanged(result)
            }
        }
    }

    override fun onDestroyImpl(context: Context, view: MapView) {
        scope.cancel()
        super.onDestroyImpl(context, view)
    }

    companion object {
        private const val TAG = "RfzMapComponent"
    }
}
