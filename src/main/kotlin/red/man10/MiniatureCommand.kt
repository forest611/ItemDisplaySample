package red.man10

import com.mojang.brigadier.Command
import com.mojang.brigadier.arguments.FloatArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.builder.RequiredArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.tree.LiteralCommandNode
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player

object MiniatureCommand {

    const val DESCRIPTION = "Builds display entity miniatures and drivable vehicles from a block selection"

    private const val PERMISSION = "itemdisplaysample.command"
    private const val DRIVING_HELP = "W/S で前後、A/D で旋回、スニークで降ります。"
    private const val DEFAULT_SCALE = 0.25f
    private const val MIN_SCALE = 0.01f
    private const val MAX_SCALE = 4f
    private const val MAX_SEAT_BLOCKS = 64f
    private const val REMOVE_RADIUS = 16.0
    private const val RIDE_RADIUS = 16.0
    private const val MAX_STRESS_VEHICLES = 200
    private const val MAX_ROTATION_INTERVAL = 20
    private const val MIN_STRESS_SPEED = 0.05f
    private const val MAX_STRESS_SPEED = 8f

    fun create(
        selections: SelectionManager,
        miniatures: MiniatureBuilder,
        vehicles: VehicleManager,
    ): LiteralCommandNode<CommandSourceStack> =
        Commands.literal("miniature")
            .requires { it.sender.hasPermission(PERMISSION) }
            .then(
                Commands.literal("wand").executes(
                    playerOnly { player, _ ->
                        player.inventory.addItem(selections.createWand())
                        player.sendMessage(
                            Component.text("範囲選択ワンドを渡しました。左クリックで始点、右クリックで終点です。", NamedTextColor.GREEN),
                        )
                    },
                ),
            )
            .then(
                Commands.literal("pos1").executes(
                    playerOnly { player, _ -> selections.setPos1(player, player.location.block) },
                ),
            )
            .then(
                Commands.literal("pos2").executes(
                    playerOnly { player, _ -> selections.setPos2(player, player.location.block) },
                ),
            )
            .then(
                Commands.literal("create")
                    .then(createBranch("item", MiniatureBuilder.DisplayKind.ITEM, selections, miniatures))
                    .then(createBranch("block", MiniatureBuilder.DisplayKind.BLOCK, selections, miniatures)),
            )
            .then(
                Commands.literal("vehicle")
                    .executes(playerOnly { player, _ -> createVehicle(player, selections, vehicles, DEFAULT_SCALE, 0f) })
                    .then(
                        Commands.argument("scale", FloatArgumentType.floatArg(MIN_SCALE, MAX_SCALE))
                            .executes(
                                playerOnly { player, context ->
                                    val scale = FloatArgumentType.getFloat(context, "scale")
                                    createVehicle(player, selections, vehicles, scale, 0f)
                                },
                            )
                            .then(
                                Commands.argument("seat", FloatArgumentType.floatArg(0f, MAX_SEAT_BLOCKS)).executes(
                                    playerOnly { player, context ->
                                        val scale = FloatArgumentType.getFloat(context, "scale")
                                        val seat = FloatArgumentType.getFloat(context, "seat")
                                        createVehicle(player, selections, vehicles, scale, seat)
                                    },
                                ),
                            ),
                    ),
            )
            .then(
                Commands.literal("ride").executes(
                    playerOnly { player, _ ->
                        val message = when (vehicles.mountNearest(player, RIDE_RADIUS)) {
                            VehicleManager.MountResult.MOUNTED ->
                                Component.text("乗り物に乗りました。$DRIVING_HELP", NamedTextColor.GREEN)
                            VehicleManager.MountResult.NO_VEHICLE ->
                                Component.text("近くに乗り物がありません。", NamedTextColor.RED)
                            VehicleManager.MountResult.OCCUPIED ->
                                Component.text("その乗り物には他のプレイヤーが乗っています。", NamedTextColor.RED)
                            VehicleManager.MountResult.ALREADY_RIDING ->
                                Component.text("すでに何かに乗っています。", NamedTextColor.RED)
                            VehicleManager.MountResult.FAILED ->
                                Component.text("乗り物に乗れませんでした。", NamedTextColor.RED)
                        }
                        player.sendMessage(message)
                    },
                ),
            )
            .then(
                Commands.literal("stress")
                    .then(
                        Commands.literal("start").then(stressArguments(selections, vehicles)),
                    )
                    .then(
                        Commands.literal("stop").executes(
                            playerOnly { player, _ ->
                                val removed = vehicles.stopStress()
                                if (removed == 0) {
                                    player.sendMessage(Component.text("負荷テスト中の乗り物はありません。", NamedTextColor.RED))
                                } else {
                                    player.sendMessage(
                                        Component.text("負荷テストの乗り物を $removed 台削除しました。", NamedTextColor.GREEN),
                                    )
                                }
                            },
                        ),
                    ),
            )
            .then(
                Commands.literal("remove").executes(
                    playerOnly { player, _ ->
                        val removed = miniatures.removeNearest(player.location, REMOVE_RADIUS)
                        if (removed == 0) {
                            player.sendMessage(Component.text("近くにミニチュアがありません。", NamedTextColor.RED))
                        } else {
                            player.sendMessage(
                                Component.text("ミニチュアを削除しました。(ディスプレイ $removed 個)", NamedTextColor.GREEN),
                            )
                        }
                    },
                ),
            )
            .build()

    private fun createBranch(
        name: String,
        kind: MiniatureBuilder.DisplayKind,
        selections: SelectionManager,
        miniatures: MiniatureBuilder,
    ): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal(name)
            .executes(playerOnly { player, _ -> createMiniature(player, selections, miniatures, DEFAULT_SCALE, kind) })
            .then(
                Commands.argument("scale", FloatArgumentType.floatArg(MIN_SCALE, MAX_SCALE)).executes(
                    playerOnly { player, context ->
                        val scale = FloatArgumentType.getFloat(context, "scale")
                        createMiniature(player, selections, miniatures, scale, kind)
                    },
                ),
            )

    private fun createVehicle(
        player: Player,
        selections: SelectionManager,
        vehicles: VehicleManager,
        scale: Float,
        seat: Float,
    ) {
        val region = selections.regionOf(player)
        if (region == null) {
            player.sendMessage(Component.text("先に始点と終点を同じワールド内で指定してください。", NamedTextColor.RED))
            return
        }
        player.sendMessage(
            describe(vehicles.create(region, player, scale, seat)) { displays ->
                "乗り物を生成しました。(ディスプレイ $displays 個) $DRIVING_HELP"
            },
        )
    }

    /** The count, then scale, rotation interval, top speed and mode, each optional once the previous one is given. */
    private fun stressArguments(
        selections: SelectionManager,
        vehicles: VehicleManager,
    ): RequiredArgumentBuilder<CommandSourceStack, Int> {
        val start = playerOnly { player, context -> startStress(player, context, selections, vehicles) }
        val mode = Commands.argument("mode", StringArgumentType.word())
            .suggests { _, builder ->
                VehicleManager.StressMode.entries.forEach { builder.suggest(it.name.lowercase()) }
                builder.buildFuture()
            }
            .executes(start)
        val speed = Commands.argument("speed", FloatArgumentType.floatArg(MIN_STRESS_SPEED, MAX_STRESS_SPEED))
            .executes(start)
            .then(mode)
        val interval = Commands.argument("interval", IntegerArgumentType.integer(1, MAX_ROTATION_INTERVAL))
            .executes(start)
            .then(speed)
        val scale = Commands.argument("scale", FloatArgumentType.floatArg(MIN_SCALE, MAX_SCALE))
            .executes(start)
            .then(interval)
        return Commands.argument("count", IntegerArgumentType.integer(1, MAX_STRESS_VEHICLES))
            .executes(start)
            .then(scale)
    }

    private fun startStress(
        player: Player,
        context: CommandContext<CommandSourceStack>,
        selections: SelectionManager,
        vehicles: VehicleManager,
    ) {
        val region = selections.regionOf(player)
        if (region == null) {
            player.sendMessage(Component.text("先に始点と終点を同じワールド内で指定してください。", NamedTextColor.RED))
            return
        }
        val count = IntegerArgumentType.getInteger(context, "count")
        val scale = optional(context, "scale", Float::class.javaObjectType) ?: DEFAULT_SCALE
        val interval = optional(context, "interval", Int::class.javaObjectType) ?: VehicleManager.ROTATION_INTERVAL
        val speed = optional(context, "speed", Float::class.javaObjectType)?.toDouble() ?: VehicleManager.MAX_SPEED
        val modeName = optional(context, "mode", String::class.java) ?: VehicleManager.StressMode.CIRCLE.name
        val mode = VehicleManager.StressMode.entries.find { it.name.equals(modeName, ignoreCase = true) }
        if (mode == null) {
            val choices = VehicleManager.StressMode.entries.joinToString(" / ") { it.name.lowercase() }
            player.sendMessage(Component.text("モードは $choices のいずれかで指定してください。", NamedTextColor.RED))
            return
        }
        val result = vehicles.startStress(region, player.location, count, scale, interval, speed, mode)
        val message = when (result) {
            is VehicleManager.StressResult.Started ->
                Component.text(
                    "負荷テストを開始しました。(乗り物 ${result.vehicles} 台 / ディスプレイ ${result.displays} 個 / " +
                        "向きの更新 $interval tick ごと / 最高速度 $speed / ${mode.name.lowercase()})",
                    NamedTextColor.GREEN,
                )
            is VehicleManager.StressResult.TooManyDisplays ->
                Component.text(
                    "ディスプレイの合計が多すぎます。(${result.displays} 個 / 上限 ${VehicleManager.STRESS_MAX_DISPLAYS})",
                    NamedTextColor.RED,
                )
            is VehicleManager.StressResult.Failed -> describe(result.reason) { "" }
        }
        player.sendMessage(message)
    }

    /** An argument that later nodes of the same branch declare, or null when the command stopped short of it. */
    private fun <T : Any> optional(context: CommandContext<CommandSourceStack>, name: String, type: Class<T>): T? =
        if (context.nodes.any { it.node.name == name }) context.getArgument(name, type) else null

    private fun createMiniature(
        player: Player,
        selections: SelectionManager,
        miniatures: MiniatureBuilder,
        scale: Float,
        kind: MiniatureBuilder.DisplayKind,
    ) {
        val region = selections.regionOf(player)
        if (region == null) {
            player.sendMessage(Component.text("先に始点と終点を同じワールド内で指定してください。", NamedTextColor.RED))
            return
        }
        player.sendMessage(
            describe(miniatures.create(region, player.location, scale, kind)) { displays ->
                "ミニチュアを生成しました。(ディスプレイ $displays 個)"
            },
        )
    }

    private fun describe(result: MiniatureBuilder.Result, created: (Int) -> String): Component =
        when (result) {
            is MiniatureBuilder.Result.Created ->
                Component.text(created(result.displays.size), NamedTextColor.GREEN)
            is MiniatureBuilder.Result.RegionTooLarge ->
                Component.text(
                    "範囲が大きすぎます。(${result.volume} ブロック / 上限 ${MiniatureBuilder.MAX_VOLUME})",
                    NamedTextColor.RED,
                )
            is MiniatureBuilder.Result.TooManyDisplays ->
                Component.text(
                    "ディスプレイの数が多すぎます。(${result.displays} 個 / 上限 ${MiniatureBuilder.MAX_DISPLAYS})",
                    NamedTextColor.RED,
                )
            MiniatureBuilder.Result.NothingToDisplay ->
                Component.text("範囲内に表示できるブロックがありません。", NamedTextColor.RED)
        }

    private fun playerOnly(
        action: (Player, CommandContext<CommandSourceStack>) -> Unit,
    ): Command<CommandSourceStack> = Command { context ->
        val player = context.source.executor as? Player
        if (player == null) {
            context.source.sender.sendMessage(
                Component.text("このコマンドはゲーム内からのみ使えます。", NamedTextColor.RED),
            )
            return@Command 0
        }
        action(player, context)
        Command.SINGLE_SUCCESS
    }
}
