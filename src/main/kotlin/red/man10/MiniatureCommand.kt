package red.man10

import com.mojang.brigadier.Command
import com.mojang.brigadier.arguments.FloatArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.tree.LiteralCommandNode
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player

object MiniatureCommand {

    const val DESCRIPTION = "Builds item or block display miniatures from a block selection"

    private const val PERMISSION = "itemdisplaysample.command"
    private const val DEFAULT_SCALE = 0.25f
    private const val MIN_SCALE = 0.01f
    private const val MAX_SCALE = 4f
    private const val REMOVE_RADIUS = 16.0

    fun create(selections: SelectionManager, miniatures: MiniatureBuilder): LiteralCommandNode<CommandSourceStack> =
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
        val message = when (val result = miniatures.create(region, player.location, scale, kind)) {
            is MiniatureBuilder.Result.Created ->
                Component.text("ミニチュアを生成しました。(ディスプレイ ${result.displays.size} 個)", NamedTextColor.GREEN)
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
        player.sendMessage(message)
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
