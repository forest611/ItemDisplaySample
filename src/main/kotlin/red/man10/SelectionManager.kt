package red.man10

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

/** Tracks each player's two selection corners, set by command or by clicking with the wand. */
class SelectionManager(plugin: ItemDisplaySample) : Listener {

    private class Selection {
        var pos1: Block? = null
        var pos2: Block? = null
    }

    private val wandKey = NamespacedKey(plugin, "wand")
    private val selections = HashMap<UUID, Selection>()

    fun createWand(): ItemStack {
        val wand = ItemStack(Material.BLAZE_ROD)
        wand.editMeta { meta ->
            meta.displayName(Component.text("ミニチュア範囲選択", NamedTextColor.GOLD))
            meta.lore(
                listOf(
                    Component.text("左クリック: 始点 / 右クリック: 終点", NamedTextColor.GRAY),
                ),
            )
            meta.persistentDataContainer.set(wandKey, PersistentDataType.BYTE, 1)
        }
        return wand
    }

    fun setPos1(player: Player, block: Block) {
        selectionOf(player).pos1 = block
        announce(player, "始点", block)
    }

    fun setPos2(player: Player, block: Block) {
        selectionOf(player).pos2 = block
        announce(player, "終点", block)
    }

    /** The player's selection, or null while a corner is missing or the corners are in different worlds. */
    fun regionOf(player: Player): Region? {
        val selection = selections[player.uniqueId] ?: return null
        val pos1 = selection.pos1 ?: return null
        val pos2 = selection.pos2 ?: return null
        if (pos1.world != pos2.world) return null
        return Region.between(pos1, pos2)
    }

    @EventHandler
    fun onInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val item = event.item ?: return
        if (!item.persistentDataContainer.has(wandKey)) return
        val block = event.clickedBlock ?: return
        when (event.action) {
            Action.LEFT_CLICK_BLOCK -> setPos1(event.player, block)
            Action.RIGHT_CLICK_BLOCK -> setPos2(event.player, block)
            else -> return
        }
        event.isCancelled = true
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        selections.remove(event.player.uniqueId)
    }

    private fun selectionOf(player: Player): Selection =
        selections.getOrPut(player.uniqueId) { Selection() }

    private fun announce(player: Player, label: String, block: Block) {
        val message = Component.text("${label}を (${block.x}, ${block.y}, ${block.z}) に設定しました。", NamedTextColor.GREEN)
        val region = regionOf(player)
        if (region == null) {
            player.sendMessage(message)
            return
        }
        player.sendMessage(
            message.append(
                Component.text(
                    " 範囲: ${region.sizeX} x ${region.sizeY} x ${region.sizeZ} (${region.volume} ブロック)",
                    NamedTextColor.GRAY,
                ),
            ),
        )
    }
}
