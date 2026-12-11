package red.man10

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import org.bukkit.plugin.java.JavaPlugin

class ItemDisplaySample : JavaPlugin() {

    override fun onEnable() {
        val selections = SelectionManager(this)
        val miniatures = MiniatureBuilder(this)
        server.pluginManager.registerEvents(selections, this)

        lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            event.registrar().register(MiniatureCommand.create(selections, miniatures), MiniatureCommand.DESCRIPTION)
        }
    }
}
