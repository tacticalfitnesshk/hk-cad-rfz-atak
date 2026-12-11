package hk.cad.rfz.atak.plugin

import com.atak.plugins.impl.AbstractPlugin
import com.atak.plugins.impl.PluginContextProvider
import gov.tak.api.plugin.IServiceController
import gov.tak.api.ui.ToolbarItem
import gov.tak.api.ui.ToolbarItemAdapter
import gov.tak.platform.marshal.MarshalManager
import hk.cad.rfz.atak.R
import hk.cad.rfz.atak.RfzDropDownReceiver
import hk.cad.rfz.atak.RfzMapComponent
import android.content.Context
import android.content.Intent
import com.atakmap.android.ipc.AtakBroadcast

/**
 * ATAK-CIV 5.x IPlugin entry point declared in assets/plugin.xml.
 */
class RfzPluginLifecycle(serviceController: IServiceController) : AbstractPlugin(
    serviceController,
    buildToolbarItem(serviceController),
    RfzMapComponent()
) {
    companion object {
        private fun buildToolbarItem(serviceController: IServiceController): ToolbarItem {
            val ctxProvider = serviceController.getService(PluginContextProvider::class.java)
            val pluginContext: Context = ctxProvider.pluginContext
            val icon = MarshalManager.marshal(
                pluginContext.resources.getDrawable(R.drawable.ic_rfz, pluginContext.theme),
                android.graphics.drawable.Drawable::class.java,
                gov.tak.api.commons.graphics.Bitmap::class.java
            )
            return ToolbarItem.Builder(
                pluginContext.getString(R.string.app_name),
                icon
            ).setListener(object : ToolbarItemAdapter() {
                override fun onClick(item: ToolbarItem) {
                    AtakBroadcast.getInstance().sendBroadcast(
                        Intent(RfzDropDownReceiver.SHOW_PLUGIN)
                    )
                }
            }).build()
        }
    }
}
