package red.man10

import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.ItemDisplay
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID

/** Rebuilds a block region as a scaled-down cluster of item displays, one display per visible block. */
class MiniatureBuilder(plugin: ItemDisplaySample) {

    sealed interface Result {
        data class Created(val displays: Int) : Result
        data class RegionTooLarge(val volume: Long) : Result
        data class TooManyDisplays(val displays: Int) : Result
        data object NothingToDisplay : Result
    }

    private class Piece(val x: Int, val y: Int, val z: Int, val item: Material)

    private val groupKey = NamespacedKey(plugin, "miniature_group")

    /**
     * Spawns the miniature with its bottom face centered on [origin].
     * Every display sits at [origin] itself and is offset through its transformation,
     * so the whole group shares one position.
     */
    fun create(region: Region, origin: Location, scale: Float): Result {
        if (region.volume > MAX_VOLUME) return Result.RegionTooLarge(region.volume)

        val pieces = collectPieces(region)
        if (pieces.isEmpty()) return Result.NothingToDisplay
        if (pieces.size > MAX_DISPLAYS) return Result.TooManyDisplays(pieces.size)

        // Displays inherit entity rotation, so a rotated origin would tilt the whole miniature.
        val anchor = origin.clone().apply {
            yaw = 0f
            pitch = 0f
        }
        val group = UUID.randomUUID().toString()
        val scaleVector = Vector3f(scale)
        for (piece in pieces) {
            // Item displays render their model centered on the entity, hence the half-block shift.
            val translation = Vector3f(
                (piece.x + 0.5f - region.sizeX / 2f) * scale,
                (piece.y + 0.5f) * scale,
                (piece.z + 0.5f - region.sizeZ / 2f) * scale,
            )
            anchor.world.spawn(anchor, ItemDisplay::class.java) { display ->
                display.setItemStack(ItemStack(piece.item))
                display.itemDisplayTransform = ItemDisplay.ItemDisplayTransform.NONE
                display.transformation = Transformation(translation, Quaternionf(), scaleVector, Quaternionf())
                display.persistentDataContainer.set(groupKey, PersistentDataType.STRING, group)
            }
        }
        return Result.Created(pieces.size)
    }

    /** Removes the miniature closest to [location] within [radius] and returns how many displays it had. */
    fun removeNearest(location: Location, radius: Double): Int {
        val nearest = location.getNearbyEntitiesByType(ItemDisplay::class.java, radius)
            .filter { groupOf(it) != null }
            .minByOrNull { it.location.distanceSquared(location) }
            ?: return 0
        val group = groupOf(nearest)
        val members = nearest.location.getNearbyEntitiesByType(ItemDisplay::class.java, GROUP_SEARCH_RADIUS)
            .filter { groupOf(it) == group }
        members.forEach { it.remove() }
        return members.size
    }

    private fun groupOf(display: ItemDisplay): String? =
        display.persistentDataContainer.get(groupKey, PersistentDataType.STRING)

    private fun collectPieces(region: Region): List<Piece> {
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
            if (types[index(x, y, z)]!!.isAir) continue
            val hidden = occludes(x - 1, y, z) && occludes(x + 1, y, z) &&
                occludes(x, y - 1, z) && occludes(x, y + 1, z) &&
                occludes(x, y, z - 1) && occludes(x, y, z + 1)
            if (hidden) continue
            // Maps blocks without an item of their own (wall torches, crops, ...) to the item that places them.
            val item = world.getBlockData(region.minX + x, region.minY + y, region.minZ + z).placementMaterial
            if (item.isAir) continue
            pieces += Piece(x, y, z, item)
        }
        return pieces
    }

    companion object {
        const val MAX_VOLUME = 100_000L
        const val MAX_DISPLAYS = 5_000

        // All displays of a group share one position, so a tight radius is enough to find its members.
        private const val GROUP_SEARCH_RADIUS = 0.5
    }
}
