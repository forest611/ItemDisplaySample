package red.man10

import org.bukkit.plugin.java.JavaPlugin

class ItemDisplaySample : JavaPlugin() {

    override fun onEnable() {
        logger.info("ItemDisplaySample ${pluginMeta.version} enabled")
    }
}
