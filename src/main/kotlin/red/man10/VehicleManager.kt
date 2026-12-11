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
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Drivable miniatures. A vehicle is an invisible root display carrying every block display and the
 * driver as passengers, so moving the root moves the whole body. Everything needed to drive it again
 * is stored on the root, which keeps vehicles usable across restarts.
 */
class VehicleManager(private val plugin: ItemDisplaySample, private val miniatures: MiniatureBuilder) {

    enum class MountResult { MOUNTED, NO_VEHICLE, OCCUPIED, ALREADY_RIDING, FAILED }

    sealed interface StressResult {
        data class Started(val vehicles: Int, val displays: Int) : StressResult
        data class TooManyDisplays(val displays: Long) : StressResult
        data class Failed(val reason: MiniatureBuilder.Result) : StressResult
    }

    /** What the driverless vehicles of a load test do. */
    enum class StressMode {
        /** Full throttle with the wheel held over: every piece turns constantly, the costliest case. */
        CIRCLE,

        /** Full throttle straight ahead until something stops the vehicle. */
        STRAIGHT,

        /** Spawned but never driven, to measure what the entities cost on their own. */
        IDLE,
    }

    /** What is asked of a vehicle for one tick; each axis is -1, 0 or 1. */
    private class Controls(val throttle: Int, val steer: Int)

    private val frontKey = NamespacedKey(plugin, "vehicle_front")
    private val seatKey = NamespacedKey(plugin, "vehicle_seat")

    // Roots that currently have a drive running, whoever or whatever is steering.
    private val driven = HashSet<UUID>()
    private val stressRoots = ArrayList<Display>()

    /**
     * Builds a vehicle from [region] around [driver] and seats them at its center.
     * The way [driver] faces, snapped to a cardinal direction, becomes the front of the build.
     * [seatBlocks] is the seat height above the bottom of the build, in source blocks.
     */
    fun create(region: Region, driver: Player, scale: Float, seatBlocks: Float): MiniatureBuilder.Result {
        val front = (driver.location.yaw / 90f).roundToInt() * 90f
        return spawn(region, driver.location, front, scale, seatBlocks, ROTATION_INTERVAL) { root ->
            driver.leaveVehicle()
            mount(root, driver)
        }
    }

    /**
     * Load test: spawns [count] driverless vehicles in a grid around [center] and drives them as [mode] says.
     * [rotationInterval] and [maxSpeed] override the normal update rate of the pieces and the normal
     * top speed (in blocks per tick), to compare settings.
     */
    fun startStress(
        region: Region,
        center: Location,
        count: Int,
        scale: Float,
        rotationInterval: Int,
        maxSpeed: Double,
        mode: StressMode,
    ): StressResult {
        val controls = when (mode) {
            StressMode.CIRCLE -> Controls(throttle = 1, steer = 1)
            StressMode.STRAIGHT -> Controls(throttle = 1, steer = 0)
            StressMode.IDLE -> null
        }
        val side = ceil(sqrt(count.toDouble())).toInt()
        var displays = 0
        for (index in 0 until count) {
            val ground = center.clone().add(
                (index % side - (side - 1) / 2.0) * STRESS_SPACING,
                0.0,
                (index / side - (side - 1) / 2.0) * STRESS_SPACING,
            )
            var spawned: Display? = null
            val result = spawn(region, ground, 0f, scale, 0f, rotationInterval) { spawned = it }
            val root = spawned
            if (result !is MiniatureBuilder.Result.Created || root == null) return StressResult.Failed(result)

            val total = result.displays.size.toLong() * count
            if (total > STRESS_MAX_DISPLAYS) {
                remove(root)
                return StressResult.TooManyDisplays(total)
            }
            displays += result.displays.size
            stressRoots += root
            if (controls != null) startDrive(root, rotationInterval, maxSpeed) { controls }
        }
        return StressResult.Started(count, displays)
    }

    /** Removes every vehicle spawned by [startStress] and returns how many there were. */
    fun stopStress(): Int {
        val roots = stressRoots.filter { it.isValid }
        roots.forEach(::remove)
        stressRoots.clear()
        return roots.size
    }

    /**
     * Spawns the body of a vehicle standing on [ground] and hands its root to [onSpawned].
     * [front] is the yaw the front of the build points at.
     */
    private fun spawn(
        region: Region,
        ground: Location,
        front: Float,
        scale: Float,
        seatBlocks: Float,
        rotationInterval: Int,
        onSpawned: (Display) -> Unit,
    ): MiniatureBuilder.Result {
        val seat = seatBlocks * scale
        // The root sits at seat height because passengers ride at the root's own position.
        val origin = ground.clone().add(0.0, seat.toDouble(), 0.0).apply {
            yaw = 0f
            pitch = 0f
        }

        val result = miniatures.create(region, origin, scale, MiniatureBuilder.DisplayKind.BLOCK, seat)
        if (result !is MiniatureBuilder.Result.Created) return result

        val root = origin.world.spawn(origin, BlockDisplay::class.java) { root ->
            root.teleportDuration = TELEPORT_DURATION
            root.persistentDataContainer.set(frontKey, PersistentDataType.FLOAT, front)
            root.persistentDataContainer.set(seatKey, PersistentDataType.FLOAT, seat)
            miniatures.addToGroup(root, result.group)
        }
        for (piece in result.displays) {
            piece.teleportDuration = rotationInterval
            piece.viewRange = VIEW_RANGE
            root.addPassenger(piece)
        }
        onSpawned(root)
        return result
    }

    private fun remove(root: Display) {
        root.passengers.filterIsInstance<Display>().forEach { it.remove() }
        root.remove()
    }

    fun mountNearest(player: Player, radius: Double): MountResult {
        if (player.vehicle != null) return MountResult.ALREADY_RIDING
        val location = player.location
        val root = location.getNearbyEntitiesByType(Display::class.java, radius)
            .filter { it.persistentDataContainer.has(frontKey) }
            .minByOrNull { it.location.distanceSquared(location) }
            ?: return MountResult.NO_VEHICLE
        if (root.uniqueId in driven || root.passengers.any { it is Player }) return MountResult.OCCUPIED
        return if (mount(root, player)) MountResult.MOUNTED else MountResult.FAILED
    }

    private fun mount(root: Display, driver: Player): Boolean {
        if (!root.addPassenger(driver)) return false
        startDrive(root, ROTATION_INTERVAL, MAX_SPEED) {
            if (driver.vehicle != root) {
                null
            } else {
                val input = driver.currentInput
                Controls(axis(input.isForward, input.isBackward), axis(input.isRight, input.isLeft))
            }
        }
        return true
    }

    private fun axis(positive: Boolean, negative: Boolean): Int = (if (positive) 1 else 0) - (if (negative) 1 else 0)

    /** Moves [root] by [controls] every tick until [controls] returns null or the vehicle is removed. */
    private fun startDrive(root: Display, rotationInterval: Int, maxSpeed: Double, controls: () -> Controls?) {
        val data = root.persistentDataContainer
        val drive = Drive(
            root = root,
            pieces = root.passengers.filterIsInstance<Display>(),
            front = data.getOrDefault(frontKey, PersistentDataType.FLOAT, 0f),
            seat = data.getOrDefault(seatKey, PersistentDataType.FLOAT, 0f),
            rotationInterval = rotationInterval,
            maxSpeed = maxSpeed,
            controls = controls,
        )
        driven += root.uniqueId
        object : BukkitRunnable() {
            override fun run() {
                if (!drive.tick()) {
                    driven -= root.uniqueId
                    cancel()
                }
            }
        }.runTaskTimer(plugin, 1L, 1L)
    }

    /** One stretch of driving a vehicle, from the moment something takes its controls. */
    private class Drive(
        private val root: Display,
        private val pieces: List<Display>,
        private val front: Float,
        private val seat: Float,
        private val rotationInterval: Int,
        private val maxSpeed: Double,
        private val controls: () -> Controls?,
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
            if (!root.isValid) return false
            val input = controls() ?: return false

            speed = when {
                input.throttle > 0 -> min(speed + ACCELERATION, maxSpeed)
                input.throttle < 0 -> max(speed - ACCELERATION, -MAX_REVERSE_SPEED)
                abs(speed) < STOP_SPEED -> 0.0
                else -> speed * FRICTION
            }
            // Steering scales with speed like a car: no turning on the spot, mirrored in reverse.
            val turned = input.steer != 0 && speed != 0.0
            if (turned) heading += (input.steer * TURN_RATE * speed / MAX_SPEED).toFloat()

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
            if (yaw != sentYaw && ticks % rotationInterval == 0) {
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
        /** Top speed in blocks per tick. */
        const val MAX_SPEED = 0.4

        // Blocks per tick, and blocks per tick squared.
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

        /** Ticks between rotation updates of the pieces while turning. */
        const val ROTATION_INTERVAL = 3

        const val STRESS_MAX_DISPLAYS = 20_000L

        // Wider than the circle a vehicle turns at full speed, so neighbours never overlap.
        private const val STRESS_SPACING = 12.0

        // In units of 64 blocks: clients stop drawing the pieces beyond about 32 blocks.
        private const val VIEW_RANGE = 0.5f

        private val DOWN = Vector(0, -1, 0)
    }
}
