package hk.cad.rfz.atak

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.atak.plugins.impl.PluginLayoutInflater
import com.atakmap.android.dropdown.DropDown
import com.atakmap.android.dropdown.DropDownReceiver
import com.atakmap.android.maps.MapView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ATAK side-panel DropDown UI displaying Hong Kong CAD RFZ sync state,
 * zone counts, feed URL configuration, and manual refresh trigger.
 */
class RfzDropDownReceiver(
    mapView: MapView,
    private val pluginContext: Context,
    private val repository: RfzRepository,
    private val scope: CoroutineScope
) : DropDownReceiver(mapView), DropDown.OnStateListener {

    private val panelView: View = PluginLayoutInflater.inflate(pluginContext, R.layout.rfz_panel, null)
    private val tvStatus: TextView = panelView.findViewById(R.id.tv_status)
    private val tvCadDate: TextView = panelView.findViewById(R.id.tv_cad_date)
    private val tvZones: TextView = panelView.findViewById(R.id.tv_zones)
    private val tvLastSync: TextView = panelView.findViewById(R.id.tv_last_sync)
    private val etFeedUrl: EditText = panelView.findViewById(R.id.et_feed_url)
    private val btnRefresh: Button = panelView.findViewById(R.id.btn_refresh)
    private val btnResetUrl: Button = panelView.findViewById(R.id.btn_reset_url)

    init {
        etFeedUrl.setText(repository.getKmzUrl())
        renderState(repository.getSavedState())

        btnRefresh.setOnClickListener {
            val enteredUrl = etFeedUrl.text.toString().trim()
            if (enteredUrl.isNotBlank()) {
                repository.setKmzUrl(enteredUrl)
            }
            btnRefresh.isEnabled = false
            tvStatus.text = "Syncing from GitHub..."
            tvStatus.setTextColor(Color.parseColor("#FFC107"))

            scope.launch {
                val result = repository.syncNow(forceDownload = true)
                withContext(Dispatchers.Main) {
                    btnRefresh.isEnabled = true
                    renderState(result)
                }
            }
        }

        btnResetUrl.setOnClickListener {
            repository.resetKmzUrl()
            etFeedUrl.setText(repository.getKmzUrl())
        }
    }

    fun notifyStateChanged(state: RfzSyncState) {
        mapView.post { renderState(state) }
    }

    private fun renderState(state: RfzSyncState) {
        tvStatus.text = state.message
        tvStatus.setTextColor(
            if (state.ok) Color.parseColor("#4CAF50") else Color.parseColor("#FF5252")
        )
        tvCadDate.text = state.cadDateHkt
        val rfzLabel = if (state.rfzCount >= 0) state.rfzCount.toString() else "--"
        val azLabel = if (state.azCount >= 0) state.azCount.toString() else "--"
        tvZones.text = "RFZ: $rfzLabel | AZ: $azLabel"
        tvLastSync.text = state.lastSyncHkt
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == SHOW_PLUGIN) {
            renderState(repository.getSavedState())
            showDropDown(
                panelView,
                HALF_WIDTH,
                FULL_HEIGHT,
                FULL_WIDTH,
                HALF_HEIGHT,
                false,
                this
            )
        }
    }

    override fun disposeImpl() = Unit
    override fun onDropDownSelectionRemoved() = Unit
    override fun onDropDownVisible(v: Boolean) = Unit
    override fun onDropDownSizeChanged(width: Double, height: Double) = Unit
    override fun onDropDownClose() = Unit

    companion object {
        const val SHOW_PLUGIN = "hk.cad.rfz.atak.SHOW_PLUGIN"
    }
}
