package red.man10

import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.data.BlockData
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.ItemDisplay
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID

/** Rebuilds a block region as a scaled-down cluster of display entities, one display per visible block. */
class MiniatureBuilder(plugin: ItemDisplaySample) {

    enum class DisplayKind {
        /** Shows each block as its item. Block states such as facing or shape are lost. */
        ITEM,

        /** Shows each block with its exact block state. */
        BLOCK,
    }

    sealed interface Result {
        data class Created(val displays: List<Display>, val group: String) : Result
        data class RegionTooLarge(val volume: Long) : Result
        data class TooManyDisplays(val displays: Int) : Result
        data object NothingToDisplay : Result
    }

    private class Piece(val x: Int, val y: Int, val z: Int, val data: BlockData)

    private val groupKey = NamespacedKey(plugin, "miniature_group")

    /**
     * Spawns the miniature with its bottom face centered on [origin].
     * Every display sits at [origin] itself and is offset through its transformation,
     * so the whole group shares one position. [verticalOffset] lowers the model relative to [origin].
     */
    fun create(
        region: Region,
        origin: Location,
        scale: Float,
        kind: DisplayKind,
        verticalOffset: Float = 0f,
    ): Result {
        if (region.volume > MAX_VOLUME) return Result.RegionTooLarge(region.volume)

        val pieces = collectPieces(region, kind)
        if (pieces.isEmpty()) return Result.NothingToDisplay
        if (pieces.size > MAX_DISPLAYS) return Result.TooManyDisplays(pieces.size)

        // Displays inherit entity rotation, so a rotated origin would tilt the whole miniature.
        val anchor = origin.clone().apply {
            yaw = 0f
            pitch = 0f
        }
        val group = UUID.randomUUID().toString()
        // Item displays render their model centered on the entity, block displays from its corner.
        val modelOffset = if (kind == DisplayKind.ITEM) 0.5f else 0f
        val displays = pieces.map { piece ->
            val transformation = Transformation(
                Vector3f(
                    (piece.x + modelOffset - region.sizeX / 2f) * scale,
                    (piece.y + modelOffset) * scale - verticalOffset,
                    (piece.z + modelOffset - region.sizeZ / 2f) * scale,
                ),
                Quaternionf(),
                Vector3f(scale),
                Quaternionf(),
            )
            val displayClass = if (kind == DisplayKind.ITEM) ItemDisplay::class.java else BlockDisplay::class.java
            anchor.world.spawn(anchor, displayClass) { display ->
                when (display) {
                    is ItemDisplay -> {
                        display.setItemStack(ItemStack(piece.data.placementMaterial))
                        display.itemDisplayTransform = ItemDisplay.ItemDisplayTransform.NONE
                    }
                    is BlockDisplay -> display.block = piece.data
                }
                display.transformation = transformation
                addToGroup(display, group)
            }
        }
        return Result.Created(displays, group)
    }

    /** Marks [display] as part of [group], so that removing the miniature removes it too. */
    fun addToGroup(display: Display, group: String) {
        display.persistentDataContainer.set(groupKey, PersistentDataType.STRING, group)
    }

    /** Removes the miniature closest to [location] within [radius] and returns how many displays it had. */
    fun removeNearest(location: Location, radius: Double): Int {
        val nearest = location.getNearbyEntitiesByType(Display::class.java, radius)
            .filter { groupOf(it) != null }
            .minByOrNull { it.location.distanceSquared(location) }
            ?: return 0
        val group = groupOf(nearest)
        val members = nearest.location.getNearbyEntitiesByType(Display::class.java, GROUP_SEARCH_RADIUS)
            .filter { groupOf(it) == group }
        members.forEach { it.remove() }
        return members.size
    }

    private fun groupOf(display: Display): String? =
        display.persistentDataContainer.get(groupKey, PersistentDataType.STRING)

    private fun collectPieces(region: Region, kind: DisplayKind): List<Piece> {
        val sizeX = region.sizeX
        val sizeY = region.sizeY
        val sizeZ = region.sizeZ
        fun index(x: Int, y: Int, z: Int) = (x * sizeY + y) * sizeZ + z

        val world = region.world
        val types = arrayOfNulls<Material>(sizeX * sizeY * sizeZ)
        for (x in 0 until sizeX) for (y in 0 until sizeY) for (z in 0 until sizeZ) {
            types[index(x, y, z)] = world.getType(region.minX + x, region.minY + y, region.minZ + z)
        }

        // Faces on the region boundary count as exposed: the blocks beyond it are not part of the miniature.
        fun occludes(x: Int, y: Int, z: Int): Boolean =
            x in 0 until sizeX && y in 0 until sizeY && z in 0 until sizeZ && types[index(x, y, z)]!!.isOccluding

        val pieces = ArrayList<Piece>()
        for (x in 0 until sizeX) for (y in 0 until sizeY) for (z in 0 until sizeZ) {
            val type = types[index(x, y, z)]!!
            if (type.isAir) continue
            val hidden = occludes(x - 1, y, z) && occludes(x + 1, y, z) &&
                occludes(x, y - 1, z) && occludes(x, y + 1, z) &&
                occludes(x, y, z - 1) && occludes(x, y, z + 1)
            if (hidden) continue
            val data = world.getBlockData(region.minX + x, region.minY + y, region.minZ + z)
            val displayable = when (kind) {
                // Blocks without an item of their own (wall torches, crops, ...) show the item that places them.
                DisplayKind.ITEM -> !data.placementMaterial.isAir
                DisplayKind.BLOCK -> type !in UNRENDERED_AS_BLOCK
            }
            if (displayable) pieces += Piece(x, y, z, data)
        }
        return pieces
    }

    companion object {
        const val MAX_VOLUME = 100_000L
        const val MAX_DISPLAYS = 5_000

        // All displays of a group share one position, so a tight radius is enough to find its members.
        private const val GROUP_SEARCH_RADIUS = 0.5

        // Block displays do not draw fluids, so these would only add invisible entities.
        private val UNRENDERED_AS_BLOCK = setOf(Material.WATER, Material.LAVA, Material.BUBBLE_COLUMN)
    }
}
