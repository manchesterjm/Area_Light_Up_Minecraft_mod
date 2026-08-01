package com.lightup;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.commands.Commands;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;

/**
 * Command handler for the /lightup command.
 *
 * <p>Registers and handles all LightUp-related commands:</p>
 * <ul>
 *   <li>{@code /lightup} - Start with default radius (64 blocks)</li>
 *   <li>{@code /lightup <radius>} - Start with custom radius (8-128 blocks)</li>
 *   <li>{@code /lightup stop} - Stop the current task</li>
 *   <li>{@code /lightup help} - Show available commands</li>
 * </ul>
 *
 * <h3>Game Modes</h3>
 * <ul>
 *   <li><b>OP Players (Level 2+):</b> Creative mode - unlimited torches</li>
 *   <li><b>Regular Players:</b> Survival mode - uses torches from inventory</li>
 * </ul>
 *
 * @author manchesterjm
 * @version 1.3.0
 * @see LightUpTask
 */
public class LightUpCommand {

    // =========================================================================
    // Constants
    // =========================================================================

    /** Default radius when no argument is provided. */
    private static final int DEFAULT_RADIUS = 64;

    /** Maximum allowed radius (covers full mob spawn distance). */
    private static final int MAX_RADIUS = 128;

    /** Minimum allowed radius. */
    private static final int MIN_RADIUS = 8;

    /** Number of torches per stack. */
    private static final int TORCHES_PER_STACK = 64;

    /** Number of torches produced per crafting recipe (1 stick + 1 coal = 4 torches). */
    private static final int TORCHES_PER_CRAFT = 4;

    /** Grid spacing used for scanning (must match LightUpTask.GRID_SPACING). */
    private static final int GRID_SPACING = 12;

    /** Search radius for finding valid torch positions near grid points. */
    private static final int SEARCH_RADIUS = 6;

    // =========================================================================
    // Command Registration
    // =========================================================================

    /**
     * Registers the /lightup command with the server's command dispatcher.
     *
     * <p>Command structure:</p>
     * <pre>
     * /lightup
     *   ├── (no args)        → show preview with DEFAULT_RADIUS
     *   ├── help             → show help message
     *   ├── stop             → stop current task
     *   ├── confirm &lt;radius&gt; → actually start the task (hidden, used by click)
     *   └── &lt;radius&gt;         → show preview with custom radius
     * </pre>
     *
     * <p>No permission required - all players can use the command.
     * OP players get creative mode (unlimited torches), regular players
     * use survival mode (torches from inventory).</p>
     *
     * @param dispatcher The server's command dispatcher
     */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("lightup")
            // No permission required - anyone can use it
            .executes(context -> showPreview(context, DEFAULT_RADIUS))
            .then(Commands.literal("help")
                .executes(LightUpCommand::executeHelp)
            )
            .then(Commands.literal("stop")
                .executes(LightUpCommand::executeStop)
            )
            .then(Commands.literal("confirm")
                .then(Commands.argument("radius", IntegerArgumentType.integer(MIN_RADIUS, MAX_RADIUS))
                    .executes(context -> executeConfirm(context, IntegerArgumentType.getInteger(context, "radius")))
                )
            )
            .then(Commands.argument("radius", IntegerArgumentType.integer(MIN_RADIUS, MAX_RADIUS))
                .executes(context -> showPreview(context, IntegerArgumentType.getInteger(context, "radius")))
            )
        );
    }

    // =========================================================================
    // Command Handlers
    // =========================================================================

    /**
     * Shows a preview of the lightup task with estimates and a clickable START button.
     *
     * <p>Calculates estimated torches needed, shows stack breakdown and crafting
     * materials, then presents a clickable button to confirm and start.</p>
     *
     * @param context The command context
     * @param radius The radius to light up
     * @return 1 on success, 0 on failure
     */
    private static int showPreview(CommandContext<CommandSourceStack> context, int radius) {
        CommandSourceStack source = context.getSource();

        // Validate: must be run by a player
        if (!source.isPlayer()) {
            source.sendFailure(Component.literal("This command must be run by a player"));
            return 0;
        }

        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Could not find player"));
            return 0;
        }

        // Check for existing active task
        if (LightUpTask.hasActiveTask(player)) {
            source.sendFailure(Component.literal("You already have a lightup task running! Use /lightup stop to cancel it."));
            return 0;
        }

        // Determine game mode
        boolean isCreativeMode = source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);

        // Scan for dark spots
        int estimatedTorches = calculateEstimatedTorches(player, radius);
        int stacks = estimatedTorches / TORCHES_PER_STACK;
        int remainder = estimatedTorches % TORCHES_PER_STACK;

        // Show header
        source.sendSuccess(() -> Component.literal("§6=== LightUp Preview ==="), false);
        source.sendSuccess(() -> Component.literal("§7Radius: §f" + radius + " blocks"), false);

        if (isCreativeMode) {
            // OP Mode - just show estimates
            source.sendSuccess(() -> Component.literal("§7Mode: §6OP Mode §7(unlimited torches)"), false);
            source.sendSuccess(() -> Component.literal(""), false);
            source.sendSuccess(() -> Component.literal("§7Estimated torches: §f" + estimatedTorches), false);
            source.sendSuccess(() -> Component.literal("§7  (" + formatStacks(stacks, remainder) + ")"), false);
        } else {
            // Survival Mode - show inventory comparison
            int torchesInInventory = countItems(player, Items.TORCH);
            int inventoryStacks = torchesInInventory / TORCHES_PER_STACK;
            int inventoryRemainder = torchesInInventory % TORCHES_PER_STACK;

            source.sendSuccess(() -> Component.literal("§7Mode: §eSurvival Mode §7(uses inventory)"), false);
            source.sendSuccess(() -> Component.literal(""), false);
            source.sendSuccess(() -> Component.literal("§7Estimated torches needed: §f" + estimatedTorches), false);
            source.sendSuccess(() -> Component.literal("§7  (" + formatStacks(stacks, remainder) + ")"), false);
            source.sendSuccess(() -> Component.literal(""), false);
            source.sendSuccess(() -> Component.literal("§7Torches in inventory: §f" + torchesInInventory), false);
            source.sendSuccess(() -> Component.literal("§7  (" + formatStacks(inventoryStacks, inventoryRemainder) + ")"), false);

            if (torchesInInventory < estimatedTorches) {
                int shortage = estimatedTorches - torchesInInventory;
                int shortageStacks = shortage / TORCHES_PER_STACK;
                int shortageRemainder = shortage % TORCHES_PER_STACK;
                int shortageMaterials = (int) Math.ceil((double) shortage / TORCHES_PER_CRAFT);

                source.sendSuccess(() -> Component.literal(""), false);
                source.sendSuccess(() -> Component.literal("§c⚠ You may be short by ~" + shortage + " torches"), false);
                source.sendSuccess(() -> Component.literal("§7  (" + formatStacks(shortageStacks, shortageRemainder) + ")"), false);
                source.sendSuccess(() -> Component.literal("§7  To craft: §f" + shortageMaterials + " sticks §7+ §f" + shortageMaterials + " coal/charcoal"), false);
            } else {
                source.sendSuccess(() -> Component.literal(""), false);
                source.sendSuccess(() -> Component.literal("§a✓ You have enough torches!"), false);
            }
        }

        // Show clickable START button
        source.sendSuccess(() -> Component.literal(""), false);
        MutableComponent startButton = Component.literal("§a§l[START]")
            .setStyle(Style.EMPTY
                .withClickEvent(new ClickEvent.RunCommand("/lightup confirm " + radius))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal("Click to start LightUp")))
            );
        MutableComponent cancelButton = Component.literal("§c[CANCEL]")
            .setStyle(Style.EMPTY
                .withHoverEvent(new HoverEvent.ShowText(Component.literal("Do nothing to cancel")))
            );
        source.sendSuccess(() -> Component.literal("").append(startButton).append(Component.literal("  ")).append(cancelButton), false);

        return 1;
    }

    /**
     * Actually starts the lightup task (called from clickable button).
     *
     * @param context The command context
     * @param radius The radius to light up
     * @return 1 on success, 0 on failure
     */
    private static int executeConfirm(CommandContext<CommandSourceStack> context, int radius) {
        CommandSourceStack source = context.getSource();

        // Validate: must be run by a player
        if (!source.isPlayer()) {
            source.sendFailure(Component.literal("This command must be run by a player"));
            return 0;
        }

        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Could not find player"));
            return 0;
        }

        // Check for existing active task
        if (LightUpTask.hasActiveTask(player)) {
            source.sendFailure(Component.literal("You already have a lightup task running! Use /lightup stop to cancel it."));
            return 0;
        }

        // Determine game mode
        boolean isCreativeMode = source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);

        // Check for torches in survival mode
        if (!isCreativeMode) {
            int torchesInInventory = countItems(player, Items.TORCH);
            if (torchesInInventory == 0) {
                source.sendFailure(Component.literal("You have no torches in your inventory!"));
                return 0;
            }
        }

        // Start the task
        String modeText = isCreativeMode ? "OP Mode" : "Survival Mode";
        source.sendSuccess(() -> Component.literal("§aStarting LightUp with radius " + radius + "... (" + modeText + ")"), false);

        LightUpTask task = new LightUpTask(player, radius, isCreativeMode);
        task.start();

        return 1;
    }

    // =========================================================================
    // Helper Methods
    // =========================================================================

    /**
     * Scans the area and counts actual dark spots that need torches.
     *
     * <p>Unlike estimation, this method actually checks each grid position
     * and searches nearby for valid torch placements, only counting spots
     * that are currently dark (blockLight == 0).</p>
     *
     * @param player The player (for world access and position)
     * @param radius The radius in blocks
     * @return Actual count of dark spots needing torches
     */
    private static int calculateEstimatedTorches(ServerPlayer player, int radius) {
        int darkSpots = 0;
        ServerLevel world = (ServerLevel) player.level();
        BlockPos center = player.blockPosition();

        int minY = Math.max(world.getMinY(), center.getY() - radius);
        int maxY = Math.min(world.getMaxY(), center.getY() + radius);

        // Scan grid positions (same as LightUpTask.buildGrid)
        for (int y = minY; y <= maxY; y += GRID_SPACING) {
            for (int x = center.getX() - radius; x <= center.getX() + radius; x += GRID_SPACING) {
                for (int z = center.getZ() - radius; z <= center.getZ() + radius; z += GRID_SPACING) {
                    // Spherical distance check
                    double dx = x - center.getX();
                    double dy = y - center.getY();
                    double dz = z - center.getZ();
                    if (dx * dx + dy * dy + dz * dz <= radius * radius) {
                        // Search nearby for a valid dark spot (same as LightUpTask.findNearestValidPosition)
                        BlockPos gridPos = new BlockPos(x, y, z);
                        if (hasValidDarkSpotNearby(world, gridPos)) {
                            darkSpots++;
                        }
                    }
                }
            }
        }

        return darkSpots;
    }

    /**
     * Checks if there is a valid dark spot for torch placement near the given position.
     *
     * @param world The world to check in
     * @param target The center position to search around
     * @return true if a valid dark spot exists within SEARCH_RADIUS
     */
    private static boolean hasValidDarkSpotNearby(ServerLevel world, BlockPos target) {
        for (int dy = -SEARCH_RADIUS; dy <= SEARCH_RADIUS; dy++) {
            for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
                for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                    BlockPos pos = target.offset(dx, dy, dz);
                    if (isValidDarkSpot(world, pos)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Checks if a position is a valid dark spot for torch placement.
     *
     * <p>Matches the validation logic in LightUpTask.isValidTorchPosition().</p>
     *
     * @param world The world to check in
     * @param pos The position to validate
     * @return true if this is a valid dark spot needing a torch
     */
    private static boolean isValidDarkSpot(ServerLevel world, BlockPos pos) {
        // Skip unloaded chunks
        if (!world.isLoaded(pos)) {
            return false;
        }

        BlockState stateAt = world.getBlockState(pos);
        BlockState stateBelow = world.getBlockState(pos.below());

        // Position must be air
        if (!stateAt.isAir()) {
            return false;
        }

        // Block above must be air (prevents underwater placement)
        if (!world.getBlockState(pos.above()).isAir()) {
            return false;
        }

        // Block below must be solid (torch needs support)
        if (!stateBelow.isRedstoneConductor(world, pos.below())) {
            return false;
        }

        // Minecraft's built-in placement check
        if (!Blocks.TORCH.defaultBlockState().canSurvive(world, pos)) {
            return false;
        }

        // Only count if actually dark (block light = 0)
        int blockLight = world.getLightEngine().getLayerListener(LightLayer.BLOCK).getLightValue(pos);
        return blockLight == 0;
    }

    /**
     * Formats a torch count as stacks and remainder.
     *
     * @param stacks Number of full stacks
     * @param remainder Extra torches beyond full stacks
     * @return Formatted string like "3 stacks + 12"
     */
    private static String formatStacks(int stacks, int remainder) {
        if (stacks == 0) {
            return remainder + " torches";
        } else if (remainder == 0) {
            return stacks + " stack" + (stacks == 1 ? "" : "s");
        } else {
            return stacks + " stack" + (stacks == 1 ? "" : "s") + " + " + remainder;
        }
    }

    /**
     * Executes the /lightup help command.
     *
     * <p>Displays a formatted help message showing all available commands
     * and their descriptions. Uses Minecraft color codes for formatting.</p>
     *
     * @param context The command context
     * @return 1 (always succeeds)
     */
    private static int executeHelp(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();

        // Display formatted help message
        source.sendSuccess(() -> Component.literal("§6=== LightUp Commands ==="), false);
        source.sendSuccess(() -> Component.literal("§e/lightup §7- Preview with default radius (" + DEFAULT_RADIUS + ")"), false);
        source.sendSuccess(() -> Component.literal("§e/lightup <radius> §7- Preview with custom radius (" + MIN_RADIUS + "-" + MAX_RADIUS + ")"), false);
        source.sendSuccess(() -> Component.literal("§e/lightup stop §7- Stop the current task"), false);
        source.sendSuccess(() -> Component.literal("§e/lightup help §7- Show this help"), false);
        source.sendSuccess(() -> Component.literal(""), false);
        source.sendSuccess(() -> Component.literal("§6=== How It Works ==="), false);
        source.sendSuccess(() -> Component.literal("§71. Run §e/lightup §7to see estimates"), false);
        source.sendSuccess(() -> Component.literal("§72. Click §a[START] §7to begin"), false);
        source.sendSuccess(() -> Component.literal("§73. Run §e/lightup stop §7to cancel"), false);
        source.sendSuccess(() -> Component.literal(""), false);
        source.sendSuccess(() -> Component.literal("§6=== Game Modes ==="), false);
        source.sendSuccess(() -> Component.literal("§eOP Players:§7 Unlimited torches (creative mode)"), false);
        source.sendSuccess(() -> Component.literal("§eRegular Players:§7 Uses torches from inventory"), false);
        source.sendSuccess(() -> Component.literal(""), false);
        source.sendSuccess(() -> Component.literal("§7Places torches in dark areas to prevent mob spawning."), false);

        return 1;
    }

    /**
     * Executes the /lightup stop command.
     *
     * <p>Stops any active LightUp task for the player. Validates that
     * the command is run by a player and that they have an active task.</p>
     *
     * @param context The command context
     * @return 1 if a task was stopped, 0 if no task existed or validation failed
     */
    private static int executeStop(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();

        // Validate: must be run by a player
        if (!source.isPlayer()) {
            source.sendFailure(Component.literal("This command must be run by a player"));
            return 0;
        }

        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Could not find player"));
            return 0;
        }

        // Attempt to stop the task
        if (LightUpTask.stopTask(player)) {
            source.sendSuccess(() -> Component.literal("LightUp task stopped."), false);
            return 1;
        } else {
            source.sendFailure(Component.literal("No active lightup task to stop."));
            return 0;
        }
    }

    /**
     * Counts how many of {@code item} the player is carrying.
     *
     * <p>Yarn's {@code PlayerInventory.count(Item)} has no direct equivalent in the
     * official 26.2 mappings, so the non-equipment slots are summed explicitly.</p>
     */
    private static int countItems(ServerPlayer player, Item item) {
        int total = 0;
        for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }
}
