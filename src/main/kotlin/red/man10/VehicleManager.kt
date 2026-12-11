package red.man10

import io.papermc.paper.entity.TeleportFlag
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Player
import org.bukkit.persistence.PersistentDataType
import org.bukkit.scheduler.BukkitRunnable
import org.bukkit.util.Vector
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Drivable miniatures. A vehicle is an invisible root display carrying every block display and the
 * driver as passengers, so moving the root moves the whole body. Everything needed to drive it again
 * is stored on the root, which keeps vehicles usable across restarts.
 */
class VehicleManager(private val plugin: ItemDisplaySample, private val miniatures: MiniatureBuilder) {

    enum class MountResult { MOUNTED, NO_VEHICLE, OCCUPIED, ALREADY_RIDING, FAILED }

    private val frontKey = NamespacedKey(plugin, "vehicle_front")
    private val seatKey = NamespacedKey(plugin, "vehicle_seat")

    /**
     * Builds a vehicle from [region] around [driver] and seats them at its center.
     * The way [driver] faces, snapped to a cardinal direction, becomes the front of the build.
     * [seatBlocks] is the seat height above the bottom of the build, in source blocks.
     */
    fun create(region: Region, driver: Player, scale: Float, seatBlocks: Float): MiniatureBuilder.Result {
        val seat = seatBlocks * scale
        // The root sits at seat height because passengers ride at the root's own position.
        val origin = driver.location.add(0.0, seat.toDouble(), 0.0).apply {
            yaw = 0f
            pitch = 0f
        }
        val front = (driver.location.yaw / 90f).roundToInt() * 90f

        val result = miniatures.create(region, origin, scale, MiniatureBuilder.DisplayKind.BLOCK, seat)
        if (result !is MiniatureBuilder.Result.Created) return result

        val root = origin.world.spawn(origin, BlockDisplay::class.java) { root ->
            root.teleportDuration = TELEPORT_DURATION
            root.persistentDataContainer.set(frontKey, PersistentDataType.FLOAT, front)
            root.persistentDataContainer.set(seatKey, PersistentDataType.FLOAT, seat)
            miniatures.addToGroup(root, result.group)
        }
        for (piece in result.displays) {
            piece.teleportDuration = ROTATION_INTERVAL
            piece.viewRange = VIEW_RANGE
            root.addPassenger(piece)
        }
        driver.leaveVehicle()
        mount(root, driver)
        return result
    }

    fun mountNearest(player: Player, radius: Double): MountResult {
        if (player.vehicle != null) return MountResult.ALREADY_RIDING
        val location = player.location
        val root = location.getNearbyEntitiesByType(Display::class.java, radius)
            .filter { it.persistentDataContainer.has(frontKey) }
            .minByOrNull { it.location.distanceSquared(location) }
            ?: return MountResult.NO_VEHICLE
        if (root.passengers.any { it is Player }) return MountResult.OCCUPIED
        return if (mount(root, player)) MountResult.MOUNTED else MountResult.FAILED
    }

    private fun mount(root: Display, driver: Player): Boolean {
        if (!root.addPassenger(driver)) return false
        val data = root.persistentDataContainer
        val drive = Drive(
            root = root,
            driver = driver,
            pieces = root.passengers.filterIsInstance<Display>(),
            front = data.getOrDefault(frontKey, PersistentDataType.FLOAT, 0f),
            seat = data.getOrDefault(seatKey, PersistentDataType.FLOAT, 0f),
        )
        object : BukkitRunnable() {
            override fun run() {
                if (!drive.tick()) cancel()
            }
        }.runTaskTimer(plugin, 1L, 1L)
        return true
    }

    /** One driver's time at the wheel; ends when they dismount or the vehicle is removed. */
    private class Drive(
        private val root: Display,
        private val driver: Player,
        private val pieces: List<Display>,
        private val front: Float,
        private val seat: Float,
    ) {
        // World yaw the front of the vehicle points at. The displays are rotated by heading - front.
        private var heading = root.location.yaw + front
        private var speed = 0.0
        private var fallSpeed = 0.0

        // Yaw the pieces were last told to face. Seeding the counter from the entity id spreads
        // the rotation updates of different vehicles over different ticks.
        private var sentYaw = Location.normalizeYaw(root.location.yaw)
        private var ticks = root.entityId

        fun tick(): Boolean {
            if (!root.isValid || driver.vehicle != root) return false

            val input = driver.currentInput
            speed = when {
                input.isForward && !input.isBackward -> min(speed + ACCELERATION, MAX_SPEED)
                input.isBackward && !input.isForward -> max(speed - ACCELERATION, -MAX_REVERSE_SPEED)
                abs(speed) < STOP_SPEED -> 0.0
                else -> speed * FRICTION
            }
            // Steering scales with speed like a car: no turning on the spot, mirrored in reverse.
            val steer = (if (input.isRight) 1 else 0) - (if (input.isLeft) 1 else 0)
            val turned = steer != 0 && speed != 0.0
            if (turned) heading += (steer * TURN_RATE * speed / MAX_SPEED).toFloat()

            val from = root.location
            val base = from.y - seat
            val radians = Math.toRadians(heading.toDouble())
            var x = from.x - sin(radians) * speed
            var z = from.z + cos(radians) * speed
            var y = if (speed != 0.0) settle(from, x, base, z) else null
            if (y == null) {
                speed = 0.0
                x = from.x
                z = from.z
                y = settle(from, x, base, z) ?: base
            }

            val yaw = Location.normalizeYaw(heading - front)
            val to = Location(from.world, x, y + seat, z, yaw, 0f)
            if (turned || to.x != from.x || to.y != from.y || to.z != from.z) {
                root.teleport(to, TeleportFlag.EntityState.RETAIN_PASSENGERS)
            }
            // Passengers do not turn with what they ride, so every piece costs a rotation packet per viewer.
            // The body therefore turns in steps, and the pieces' teleport duration glides between them.
            ticks++
            if (yaw != sentYaw && ticks % ROTATION_INTERVAL == 0) {
                pieces.forEach { it.setRotation(yaw, 0f) }
                sentYaw = yaw
            }
            return true
        }

        /**
         * Height the bottom of the vehicle ends up at when its center moves to [x], [z] from height [base]:
         * up a step, down by this tick's fall, or resting on the ground. Null when a wall is in the way.
         */
        private fun settle(from: Location, x: Double, base: Double, z: Double): Double? {
            val world = from.world
            if (!world.isChunkLoaded(Location.locToBlock(x) shr 4, Location.locToBlock(z) shr 4)) return null

            val drop = fallSpeed + GRAVITY
            val probe = Location(world, x, base + STEP_HEIGHT + PROBE_MARGIN, z)
            val hit = world.rayTraceBlocks(
                probe,
                DOWN,
                STEP_HEIGHT + PROBE_MARGIN + drop,
                FluidCollisionMode.NEVER,
                true,
            )
            if (hit == null) {
                fallSpeed = drop
                return max(base - drop, world.minHeight.toDouble())
            }
            // A probe that starts inside a block reports a hit at its own height, which lands above the step limit.
            val ground = hit.hitPosition.y
            if (ground > base + STEP_HEIGHT) return null
            fallSpeed = 0.0
            return ground
        }
    }

    companion object {
        // Blocks per tick, and blocks per tick squared.
        private const val MAX_SPEED = 0.4
        private const val MAX_REVERSE_SPEED = 0.15
        private const val ACCELERATION = 0.02
        private const val FRICTION = 0.9
        private const val STOP_SPEED = 0.005
        private const val GRAVITY = 0.08

        // Degrees per tick at full speed.
        private const val TURN_RATE = 5.0

        private const val STEP_HEIGHT = 1.0
        private const val PROBE_MARGIN = 0.01

        // Ticks the client takes to glide to each new position. One tick would be enough when updates arrive
        // evenly, but then every late server tick shows as a freeze followed by a jump, which riders feel
        // as stutter. Three ticks spreads the catch-up, like vanilla entity movement does.
        private const val TELEPORT_DURATION = 3

        // Ticks between rotation updates of the pieces while turning.
        private const val ROTATION_INTERVAL = 3

        // In units of 64 blocks: clients stop drawing the pieces beyond about 32 blocks.
        private const val VIEW_RANGE = 0.5f

        private val DOWN = Vector(0, -1, 0)
    }
}
