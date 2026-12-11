package red.man10

import org.bukkit.World
import org.bukkit.block.Block
import kotlin.math.max
import kotlin.math.min

/** Inclusive cuboid of blocks in a single world. */
class Region(
    val world: World,
    val minX: Int,
    val minY: Int,
    val minZ: Int,
    val maxX: Int,
    val maxY: Int,
    val maxZ: Int,
) {
    val sizeX: Int get() = maxX - minX + 1
    val sizeY: Int get() = maxY - minY + 1
    val sizeZ: Int get() = maxZ - minZ + 1
    val volume: Long get() = sizeX.toLong() * sizeY * sizeZ

    companion object {
        fun between(a: Block, b: Block): Region = Region(
            a.world,
            min(a.x, b.x), min(a.y, b.y), min(a.z, b.z),
            max(a.x, b.x), max(a.y, b.y), max(a.z, b.z),
        )
    }
}
