package com.lightup;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.command.permission.Permission;
import net.minecraft.command.permission.PermissionLevel;
import net.minecraft.item.Items;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.HoverEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.LightType;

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
 * @author Claude Code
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
    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(CommandManager.literal("lightup")
            // No permission required - anyone can use it
            .executes(context -> showPreview(context, DEFAULT_RADIUS))
            .then(CommandManager.literal("help")
                .executes(LightUpCommand::executeHelp)
            )
            .then(CommandManager.literal("stop")
                .executes(LightUpCommand::executeStop)
            )
            .then(CommandManager.literal("confirm")
                .then(CommandManager.argument("radius", IntegerArgumentType.integer(MIN_RADIUS, MAX_RADIUS))
                    .executes(context -> executeConfirm(context, IntegerArgumentType.getInteger(context, "radius")))
                )
            )
            .then(CommandManager.argument("radius", IntegerArgumentType.integer(MIN_RADIUS, MAX_RADIUS))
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
    private static int showPreview(CommandContext<ServerCommandSource> context, int radius) {
        ServerCommandSource source = context.getSource();

        // Validate: must be run by a player
        if (!source.isExecutedByPlayer()) {
            source.sendError(Text.literal("This command must be run by a player"));
            return 0;
        }

        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Could not find player"));
            return 0;
        }

        // Check for existing active task
        if (LightUpTask.hasActiveTask(player)) {
            source.sendError(Text.literal("You already have a lightup task running! Use /lightup stop to cancel it."));
            return 0;
        }

        // Determine game mode
        boolean isCreativeMode = source.getPermissions().hasPermission(
            new Permission.Level(PermissionLevel.GAMEMASTERS));

        // Scan for dark spots
        int estimatedTorches = calculateEstimatedTorches(player, radius);
        int stacks = estimatedTorches / TORCHES_PER_STACK;
        int remainder = estimatedTorches % TORCHES_PER_STACK;

        // Show header
        source.sendFeedback(() -> Text.literal("§6=== LightUp Preview ==="), false);
        source.sendFeedback(() -> Text.literal("§7Radius: §f" + radius + " blocks"), false);

        if (isCreativeMode) {
            // OP Mode - just show estimates
            source.sendFeedback(() -> Text.literal("§7Mode: §6OP Mode §7(unlimited torches)"), false);
            source.sendFeedback(() -> Text.literal(""), false);
            source.sendFeedback(() -> Text.literal("§7Estimated torches: §f" + estimatedTorches), false);
            source.sendFeedback(() -> Text.literal("§7  (" + formatStacks(stacks, remainder) + ")"), false);
        } else {
            // Survival Mode - show inventory comparison
            int torchesInInventory = player.getInventory().count(Items.TORCH);
            int inventoryStacks = torchesInInventory / TORCHES_PER_STACK;
            int inventoryRemainder = torchesInInventory % TORCHES_PER_STACK;

            source.sendFeedback(() -> Text.literal("§7Mode: §eSurvival Mode §7(uses inventory)"), false);
            source.sendFeedback(() -> Text.literal(""), false);
            source.sendFeedback(() -> Text.literal("§7Estimated torches needed: §f" + estimatedTorches), false);
            source.sendFeedback(() -> Text.literal("§7  (" + formatStacks(stacks, remainder) + ")"), false);
            source.sendFeedback(() -> Text.literal(""), false);
            source.sendFeedback(() -> Text.literal("§7Torches in inventory: §f" + torchesInInventory), false);
            source.sendFeedback(() -> Text.literal("§7  (" + formatStacks(inventoryStacks, inventoryRemainder) + ")"), false);

            if (torchesInInventory < estimatedTorches) {
                int shortage = estimatedTorches - torchesInInventory;
                int shortageStacks = shortage / TORCHES_PER_STACK;
                int shortageRemainder = shortage % TORCHES_PER_STACK;
                int shortageMaterials = (int) Math.ceil((double) shortage / TORCHES_PER_CRAFT);

                source.sendFeedback(() -> Text.literal(""), false);
                source.sendFeedback(() -> Text.literal("§c⚠ You may be short by ~" + shortage + " torches"), false);
                source.sendFeedback(() -> Text.literal("§7  (" + formatStacks(shortageStacks, shortageRemainder) + ")"), false);
                source.sendFeedback(() -> Text.literal("§7  To craft: §f" + shortageMaterials + " sticks §7+ §f" + shortageMaterials + " coal/charcoal"), false);
            } else {
                source.sendFeedback(() -> Text.literal(""), false);
                source.sendFeedback(() -> Text.literal("§a✓ You have enough torches!"), false);
            }
        }

        // Show clickable START button
        source.sendFeedback(() -> Text.literal(""), false);
        MutableText startButton = Text.literal("§a§l[START]")
            .setStyle(Style.EMPTY
                .withClickEvent(new ClickEvent.RunCommand("/lightup confirm " + radius))
                .withHoverEvent(new HoverEvent.ShowText(Text.literal("Click to start LightUp")))
            );
        MutableText cancelButton = Text.literal("§c[CANCEL]")
            .setStyle(Style.EMPTY
                .withHoverEvent(new HoverEvent.ShowText(Text.literal("Do nothing to cancel")))
            );
        source.sendFeedback(() -> Text.literal("").append(startButton).append(Text.literal("  ")).append(cancelButton), false);

        return 1;
    }

    /**
     * Actually starts the lightup task (called from clickable button).
     *
     * @param context The command context
     * @param radius The radius to light up
     * @return 1 on success, 0 on failure
     */
    private static int executeConfirm(CommandContext<ServerCommandSource> context, int radius) {
        ServerCommandSource source = context.getSource();

        // Validate: must be run by a player
        if (!source.isExecutedByPlayer()) {
            source.sendError(Text.literal("This command must be run by a player"));
            return 0;
        }

        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Could not find player"));
            return 0;
        }

        // Check for existing active task
        if (LightUpTask.hasActiveTask(player)) {
            source.sendError(Text.literal("You already have a lightup task running! Use /lightup stop to cancel it."));
            return 0;
        }

        // Determine game mode
        boolean isCreativeMode = source.getPermissions().hasPermission(
            new Permission.Level(PermissionLevel.GAMEMASTERS));

        // Check for torches in survival mode
        if (!isCreativeMode) {
            int torchesInInventory = player.getInventory().count(Items.TORCH);
            if (torchesInInventory == 0) {
                source.sendError(Text.literal("You have no torches in your inventory!"));
                return 0;
            }
        }

        // Start the task
        String modeText = isCreativeMode ? "OP Mode" : "Survival Mode";
        source.sendFeedback(() -> Text.literal("§aStarting LightUp with radius " + radius + "... (" + modeText + ")"), false);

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
    private static int calculateEstimatedTorches(ServerPlayerEntity player, int radius) {
        int darkSpots = 0;
        ServerWorld world = (ServerWorld) player.getEntityWorld();
        BlockPos center = player.getBlockPos();

        int minY = Math.max(world.getBottomY(), center.getY() - radius);
        int maxY = Math.min(world.getTopYInclusive(), center.getY() + radius);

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
    private static boolean hasValidDarkSpotNearby(ServerWorld world, BlockPos target) {
        for (int dy = -SEARCH_RADIUS; dy <= SEARCH_RADIUS; dy++) {
            for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
                for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                    BlockPos pos = target.add(dx, dy, dz);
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
    private static boolean isValidDarkSpot(ServerWorld world, BlockPos pos) {
        // Skip unloaded chunks
        if (!world.isChunkLoaded(pos)) {
            return false;
        }

        BlockState stateAt = world.getBlockState(pos);
        BlockState stateBelow = world.getBlockState(pos.down());

        // Position must be air
        if (!stateAt.isAir()) {
            return false;
        }

        // Block above must be air (prevents underwater placement)
        if (!world.getBlockState(pos.up()).isAir()) {
            return false;
        }

        // Block below must be solid (torch needs support)
        if (!stateBelow.isSolidBlock(world, pos.down())) {
            return false;
        }

        // Minecraft's built-in placement check
        if (!Blocks.TORCH.getDefaultState().canPlaceAt(world, pos)) {
            return false;
        }

        // Only count if actually dark (block light = 0)
        int blockLight = world.getLightLevel(LightType.BLOCK, pos);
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
    private static int executeHelp(CommandContext<ServerCommandSource> context) {
        ServerCommandSource source = context.getSource();

        // Display formatted help message
        source.sendFeedback(() -> Text.literal("§6=== LightUp Commands ==="), false);
        source.sendFeedback(() -> Text.literal("§e/lightup §7- Preview with default radius (" + DEFAULT_RADIUS + ")"), false);
        source.sendFeedback(() -> Text.literal("§e/lightup <radius> §7- Preview with custom radius (" + MIN_RADIUS + "-" + MAX_RADIUS + ")"), false);
        source.sendFeedback(() -> Text.literal("§e/lightup stop §7- Stop the current task"), false);
        source.sendFeedback(() -> Text.literal("§e/lightup help §7- Show this help"), false);
        source.sendFeedback(() -> Text.literal(""), false);
        source.sendFeedback(() -> Text.literal("§6=== How It Works ==="), false);
        source.sendFeedback(() -> Text.literal("§71. Run §e/lightup §7to see estimates"), false);
        source.sendFeedback(() -> Text.literal("§72. Click §a[START] §7to begin"), false);
        source.sendFeedback(() -> Text.literal("§73. Run §e/lightup stop §7to cancel"), false);
        source.sendFeedback(() -> Text.literal(""), false);
        source.sendFeedback(() -> Text.literal("§6=== Game Modes ==="), false);
        source.sendFeedback(() -> Text.literal("§eOP Players:§7 Unlimited torches (creative mode)"), false);
        source.sendFeedback(() -> Text.literal("§eRegular Players:§7 Uses torches from inventory"), false);
        source.sendFeedback(() -> Text.literal(""), false);
        source.sendFeedback(() -> Text.literal("§7Places torches in dark areas to prevent mob spawning."), false);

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
    private static int executeStop(CommandContext<ServerCommandSource> context) {
        ServerCommandSource source = context.getSource();

        // Validate: must be run by a player
        if (!source.isExecutedByPlayer()) {
            source.sendError(Text.literal("This command must be run by a player"));
            return 0;
        }

        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Could not find player"));
            return 0;
        }

        // Attempt to stop the task
        if (LightUpTask.stopTask(player)) {
            source.sendFeedback(() -> Text.literal("LightUp task stopped."), false);
            return 1;
        } else {
            source.sendError(Text.literal("No active lightup task to stop."));
            return 0;
        }
    }
}
