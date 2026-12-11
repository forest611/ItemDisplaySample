package red.man10

import com.mojang.brigadier.Command
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.tree.LiteralCommandNode
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player

object MiniatureCommand {

    const val DESCRIPTION = "Builds item display miniatures from a block selection"

    private const val PERMISSION = "itemdisplaysample.command"

    fun create(selections: SelectionManager): LiteralCommandNode<CommandSourceStack> =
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
            .build()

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
