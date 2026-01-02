package com.lightup;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.LightType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Asynchronous task that places torches in dark areas around a player.
 *
 * <p>This class implements a two-phase grid-based algorithm to efficiently
 * light up large areas without causing server lag:</p>
 *
 * <h3>Phase 1: Grid Placement</h3>
 * <ul>
 *   <li>Creates a 3D grid of positions spaced 12 blocks apart</li>
 *   <li>12-block spacing ensures torch light overlap (torches illuminate 14 blocks)</li>
 *   <li>For each grid point, finds the nearest valid torch position</li>
 *   <li>Places ONE torch every 2 ticks (~10 torches/second) to avoid lag</li>
 * </ul>
 *
 * <h3>Phase 2: Cleanup Scan</h3>
 * <ul>
 *   <li>After grid completion, performs one final scan for missed dark spots</li>
 *   <li>Catches caves, corners, and irregular terrain the grid missed</li>
 *   <li>Completes when no more dark spots are found</li>
 * </ul>
 *
 * <h3>Game Modes</h3>
 * <ul>
 *   <li><b>Creative Mode (OP):</b> Torches placed without consuming inventory</li>
 *   <li><b>Survival Mode:</b> Torches consumed from player inventory as placed</li>
 * </ul>
 *
 * <h3>Performance</h3>
 * <p>With a 128-block radius, the grid approach checks ~9,000 positions instead
 * of scanning 17 million blocks, making it feasible for server use.</p>
 *
 * <h3>Thread Safety</h3>
 * <p>Uses a static map to track active tasks per player. Each player can only
 * have one active task at a time. Tasks can be stopped via {@link #stopTask(ServerPlayerEntity)}.</p>
 *
 * @author Claude Code
 * @version 1.1.0
 * @see LightUpCommand
 */
public class LightUpTask {

    // =========================================================================
    // Static Fields
    // =========================================================================

    /**
     * Map of active tasks by player UUID.
     * Used to prevent duplicate tasks and enable task stopping.
     */
    private static final Map<UUID, LightUpTask> ACTIVE_TASKS = new HashMap<>();

    /**
     * Grid spacing in blocks between torch placement points.
     * Set to 12 because torches illuminate 14 blocks, ensuring overlap.
     */
    private static final int GRID_SPACING = 12;

    /**
     * Number of game ticks to wait between torch placements.
     * 2 ticks = ~10 torches per second, balancing speed and server load.
     */
    private static final int TICKS_BETWEEN_TORCHES = 2;

    /**
     * Estimation factor for torch count calculation.
     * About 60% of grid positions typically result in valid torch placements.
     */
    private static final double TORCH_ESTIMATION_FACTOR = 0.6;

    // =========================================================================
    // Instance Fields
    // =========================================================================

    /** The player who initiated this task. */
    private final ServerPlayerEntity player;

    /** UUID of the player, used as key in ACTIVE_TASKS map. */
    private final UUID playerId;

    /** Radius in blocks around the player to light up. */
    private final int radius;

    /** Center position (player's location when task started). */
    private final BlockPos center;

    /** The world to place torches in. */
    private final ServerWorld world;

    /** Whether player is in creative mode (OP) - torches not consumed from inventory. */
    private final boolean isCreativeMode;

    /** List of grid positions to check during Phase 1. */
    private List<BlockPos> gridPositions;

    /** Current index in gridPositions list. */
    private int gridIndex = 0;

    /** Total torches placed so far. */
    private int torchesPlaced = 0;

    /** Tick counter for rate limiting torch placement. */
    private int tickCounter = 0;

    /** System time when task started (for elapsed time calculation). */
    private long startTime;

    /** Whether this instance has registered a tick handler. */
    private boolean registered = false;

    /** Whether Phase 1 (grid placement) is complete. */
    private boolean gridComplete = false;

    /** Whether Phase 2 (cleanup scan) is complete. */
    private boolean cleanupDone = false;

    /** Estimated number of torches needed for the full area. */
    private int estimatedTorchesNeeded = 0;

    /** Whether inventory was exhausted (survival mode only). */
    private boolean inventoryExhausted = false;

    // =========================================================================
    // Constructor
    // =========================================================================

    /**
     * Creates a new LightUp task for the specified player.
     *
     * <p>The task will light up a spherical area centered on the player's
     * current position. Call {@link #start()} to begin execution.</p>
     *
     * @param player The player initiating the task
     * @param radius The radius in blocks to light up (typically 8-128)
     * @param isCreativeMode True if OP (unlimited torches), false for survival (uses inventory)
     */
    public LightUpTask(ServerPlayerEntity player, int radius, boolean isCreativeMode) {
        this.player = player;
        this.playerId = player.getUuid();
        this.radius = radius;
        this.center = player.getBlockPos();
        this.world = player.getEntityWorld();
        this.isCreativeMode = isCreativeMode;
        this.gridPositions = new ArrayList<>();
    }

    // =========================================================================
    // Static Methods
    // =========================================================================

    /**
     * Checks if a player has an active LightUp task running.
     *
     * @param player The player to check
     * @return true if the player has an active task, false otherwise
     */
    public static boolean hasActiveTask(ServerPlayerEntity player) {
        return ACTIVE_TASKS.containsKey(player.getUuid());
    }

    /**
     * Stops an active task for the specified player.
     *
     * <p>Sends a message to the player with the number of torches placed
     * before stopping. Logs the stop event.</p>
     *
     * @param player The player whose task should be stopped
     * @return true if a task was stopped, false if no active task existed
     */
    public static boolean stopTask(ServerPlayerEntity player) {
        LightUpTask task = ACTIVE_TASKS.remove(player.getUuid());
        if (task != null) {
            task.player.sendMessage(Text.literal("LightUp stopped. Placed " + task.torchesPlaced + " torches before stopping."), false);
            LightUpMod.LOGGER.info("LightUp task stopped by user {} - {} torches placed", player.getName().getString(), task.torchesPlaced);
            return true;
        }
        return false;
    }

    // =========================================================================
    // Public Methods
    // =========================================================================

    /**
     * Starts the LightUp task.
     *
     * <p>Registers this task in ACTIVE_TASKS, builds the grid of positions
     * to check, and registers a tick handler to process positions over time.</p>
     *
     * <p><b>Note:</b> The preview with estimates is shown by LightUpCommand.showPreview()
     * before this method is called. This method just starts the actual work.</p>
     *
     * <p><b>Note:</b> The tick handler persists even after task completion.
     * It exits early if this instance is no longer the active task.</p>
     */
    public void start() {
        ACTIVE_TASKS.put(playerId, this);
        startTime = System.currentTimeMillis();

        buildGrid();
        estimatedTorchesNeeded = calculateEstimatedTorches();

        // Simple start message (detailed estimates already shown in preview)
        String modeText = isCreativeMode ? "OP Mode" : "Survival Mode";
        player.sendMessage(Text.literal("§7Scanning " + gridPositions.size() + " grid positions... (" + modeText + ")"), false);

        LightUpMod.LOGGER.info("LightUp task started for {} - {} grid positions, creative={}",
            player.getName().getString(), gridPositions.size(), isCreativeMode);

        // Register tick handler (only once per instance)
        if (!registered) {
            registered = true;
            ServerTickEvents.END_SERVER_TICK.register(server -> tick());
        }
    }

    // =========================================================================
    // Private Methods - Inventory Management
    // =========================================================================

    /**
     * Calculates the estimated number of torches needed for the area.
     *
     * <p>Uses the grid position count multiplied by an estimation factor,
     * since not all grid positions will have valid torch placements.</p>
     *
     * @return Estimated number of torches needed
     */
    private int calculateEstimatedTorches() {
        return (int) Math.ceil(gridPositions.size() * TORCH_ESTIMATION_FACTOR);
    }

    /**
     * Counts the number of torches in the player's inventory.
     *
     * @return Total torch count across all inventory slots
     */
    private int countTorchesInInventory() {
        return player.getInventory().count(Items.TORCH);
    }

    /**
     * Attempts to consume one torch from the player's inventory.
     *
     * <p>Searches through inventory for torch stacks and decrements
     * the first one found.</p>
     *
     * @return true if a torch was consumed, false if inventory has no torches
     */
    private boolean consumeTorchFromInventory() {
        var inventory = player.getInventory();

        // Search main inventory and hotbar
        for (int i = 0; i < inventory.size(); i++) {
            ItemStack stack = inventory.getStack(i);
            if (stack.getItem() == Items.TORCH && stack.getCount() > 0) {
                stack.decrement(1);
                if (stack.isEmpty()) {
                    inventory.setStack(i, ItemStack.EMPTY);
                }
                return true;
            }
        }

        return false;
    }

    // =========================================================================
    // Private Methods - Grid Building
    // =========================================================================

    /**
     * Builds the grid of positions to check during Phase 1.
     *
     * <p>Creates a 3D grid of positions spaced {@link #GRID_SPACING} blocks apart,
     * filtered to only include positions within a spherical radius of the center.</p>
     */
    private void buildGrid() {
        int minY = Math.max(world.getBottomY(), center.getY() - radius);
        int maxY = Math.min(world.getTopYInclusive(), center.getY() + radius);

        for (int y = minY; y <= maxY; y += GRID_SPACING) {
            for (int x = center.getX() - radius; x <= center.getX() + radius; x += GRID_SPACING) {
                for (int z = center.getZ() - radius; z <= center.getZ() + radius; z += GRID_SPACING) {
                    BlockPos gridPos = new BlockPos(x, y, z);

                    // Only include positions within spherical radius
                    if (gridPos.isWithinDistance(center, radius)) {
                        gridPositions.add(gridPos);
                    }
                }
            }
        }
    }

    // =========================================================================
    // Private Methods - Tick Processing
    // =========================================================================

    /**
     * Called every server tick to process the task.
     *
     * <p>This method is rate-limited by {@link #TICKS_BETWEEN_TORCHES} to avoid
     * server lag. It dispatches to the appropriate phase handler.</p>
     *
     * <p><b>Important:</b> Checks if THIS instance is still the active task
     * to handle the case where a new task replaced this one (stale handler).</p>
     */
    private void tick() {
        // Check if THIS task is still the active one (not a stale tick handler)
        if (ACTIVE_TASKS.get(playerId) != this) {
            return;
        }

        // Check if player is still online
        if (player.isDisconnected() || player.isRemoved()) {
            cancel("Player disconnected");
            return;
        }

        // Check if inventory was exhausted (survival mode)
        if (inventoryExhausted) {
            completeExhausted();
            return;
        }

        // Rate limiting: wait between torch placements
        tickCounter++;
        if (tickCounter < TICKS_BETWEEN_TORCHES) {
            return;
        }
        tickCounter = 0;

        // Dispatch to appropriate phase
        if (!gridComplete) {
            processNextGridPosition();
        } else if (!cleanupDone) {
            doCleanupScan();
        } else {
            complete();
        }
    }

    // =========================================================================
    // Private Methods - Phase 1: Grid Placement
    // =========================================================================

    /**
     * Processes the next grid position in Phase 1.
     *
     * <p>Iterates through grid positions until finding one with a valid
     * torch placement nearby. Places one torch and returns (one per tick).</p>
     *
     * <p>For survival mode, consumes a torch from inventory before placing.
     * If inventory is empty, sets the exhausted flag.</p>
     *
     * <p>Sends progress updates every 50 torches.</p>
     */
    private void processNextGridPosition() {
        while (gridIndex < gridPositions.size()) {
            BlockPos gridPos = gridPositions.get(gridIndex);
            gridIndex++;

            BlockPos torchPos = findValidPositionNear(gridPos);

            if (torchPos != null) {
                // Try to place the torch
                if (placeTorch(torchPos)) {
                    torchesPlaced++;

                    // Progress update every 50 torches
                    if (torchesPlaced % 50 == 0) {
                        int percent = (gridIndex * 100) / gridPositions.size();
                        player.sendMessage(Text.literal("Grid progress: " + percent + "% (" + torchesPlaced + " torches)"), false);
                    }

                    return; // One torch per tick
                } else {
                    // Inventory exhausted (survival mode)
                    return;
                }
            }
        }

        // All grid positions processed, move to cleanup phase
        gridComplete = true;
        player.sendMessage(Text.literal("Grid complete with " + torchesPlaced + " torches. Scanning for missed spots..."), false);
    }

    /**
     * Attempts to place a torch at the specified position.
     *
     * <p>For creative mode (OP), places directly. For survival mode,
     * consumes a torch from inventory first.</p>
     *
     * @param pos The position to place the torch
     * @return true if torch was placed, false if inventory exhausted (survival mode)
     */
    private boolean placeTorch(BlockPos pos) {
        if (!isCreativeMode) {
            // Survival mode - consume from inventory
            if (!consumeTorchFromInventory()) {
                inventoryExhausted = true;
                return false;
            }
        }

        // Place the torch
        world.setBlockState(pos, Blocks.TORCH.getDefaultState(), Block.NOTIFY_ALL);
        return true;
    }

    /**
     * Finds a valid torch position near the target grid point.
     *
     * <p>Searches in a cube of radius {@link #GRID_SPACING}/2 around the target,
     * returning the valid position closest to the target.</p>
     *
     * @param target The grid position to search around
     * @return The best valid position, or null if none found
     */
    private BlockPos findValidPositionNear(BlockPos target) {
        int searchRadius = GRID_SPACING / 2;

        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;

        for (int dy = -searchRadius; dy <= searchRadius; dy++) {
            for (int dx = -searchRadius; dx <= searchRadius; dx++) {
                for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                    BlockPos pos = target.add(dx, dy, dz);

                    if (isValidTorchPosition(pos)) {
                        double dist = pos.getSquaredDistance(target);
                        if (dist < bestDist) {
                            best = pos;
                            bestDist = dist;
                        }
                    }
                }
            }
        }

        return best;
    }

    // =========================================================================
    // Private Methods - Phase 2: Cleanup Scan
    // =========================================================================

    /**
     * Performs the cleanup scan in Phase 2.
     *
     * <p>Scans the entire radius for any remaining dark spots that the grid
     * placement missed (caves, corners, irregular terrain). Places one torch
     * per tick when a dark spot is found.</p>
     *
     * <p>For survival mode, checks inventory before each placement.</p>
     */
    private void doCleanupScan() {
        int minY = Math.max(world.getBottomY(), center.getY() - radius);
        int maxY = Math.min(world.getTopYInclusive(), center.getY() + radius);

        for (int y = minY; y <= maxY; y++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos pos = new BlockPos(center.getX() + dx, y, center.getZ() + dz);

                    if (!pos.isWithinDistance(center, radius)) {
                        continue;
                    }

                    if (isValidTorchPosition(pos)) {
                        if (placeTorch(pos)) {
                            torchesPlaced++;
                            return; // One torch per tick
                        } else {
                            // Inventory exhausted
                            return;
                        }
                    }
                }
            }
        }

        // No more dark spots found
        cleanupDone = true;
    }

    // =========================================================================
    // Private Methods - Validation
    // =========================================================================

    /**
     * Checks if a position is valid for torch placement.
     *
     * <p>A position is valid if:</p>
     * <ol>
     *   <li>The chunk is loaded</li>
     *   <li>The position is air</li>
     *   <li>The block above is air (prevents underwater placement)</li>
     *   <li>The block below is solid (torch needs support)</li>
     *   <li>Minecraft's placement check passes</li>
     *   <li>Block light level is 0 (actually dark)</li>
     * </ol>
     *
     * @param pos The position to validate
     * @return true if a torch can and should be placed here
     */
    private boolean isValidTorchPosition(BlockPos pos) {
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

        // Block above must be air (prevents underwater/under-lava placement)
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

        // Only place in complete darkness (block light = 0)
        int blockLight = world.getLightLevel(LightType.BLOCK, pos);
        return blockLight == 0;
    }

    // =========================================================================
    // Private Methods - Task Completion
    // =========================================================================

    /**
     * Completes the task successfully (all dark spots lit).
     *
     * <p>Removes the task from ACTIVE_TASKS, calculates elapsed time,
     * and sends a completion message to the player.</p>
     */
    private void complete() {
        ACTIVE_TASKS.remove(playerId);

        long elapsed = System.currentTimeMillis() - startTime;
        double seconds = elapsed / 1000.0;

        String message = String.format("LightUp complete! Placed %d torches in %.1fs",
            torchesPlaced, seconds);

        player.sendMessage(Text.literal(message), false);
        LightUpMod.LOGGER.info("LightUp task completed for {} - {}", player.getName().getString(), message);
    }

    /**
     * Completes the task due to inventory exhaustion (survival mode).
     *
     * <p>Calculates remaining dark spots and informs player how many
     * more torches they need to craft to finish the area.</p>
     */
    private void completeExhausted() {
        ACTIVE_TASKS.remove(playerId);

        long elapsed = System.currentTimeMillis() - startTime;
        double seconds = elapsed / 1000.0;

        // Estimate remaining torches needed
        int remainingGridPositions = gridPositions.size() - gridIndex;
        int estimatedRemaining = (int) Math.ceil(remainingGridPositions * TORCH_ESTIMATION_FACTOR);

        // Add some extra for cleanup phase if we didn't reach it
        if (!gridComplete) {
            estimatedRemaining += (int) (estimatedRemaining * 0.1); // +10% for cleanup
        }

        // Calculate stacks and crafting materials
        int stacks = estimatedRemaining / 64;
        int remainder = estimatedRemaining % 64;
        int craftingMaterials = (int) Math.ceil((double) estimatedRemaining / 4);
        String stacksText = formatStacks(stacks, remainder);

        player.sendMessage(Text.literal("§c[Inventory Exhausted]§r LightUp stopped."), false);
        player.sendMessage(Text.literal("  Torches placed: §f" + torchesPlaced), false);
        player.sendMessage(Text.literal("  Time elapsed: §f" + String.format("%.1fs", seconds)), false);
        player.sendMessage(Text.literal(""), false);
        player.sendMessage(Text.literal("  §eEstimated torches still needed: §f~" + estimatedRemaining), false);
        player.sendMessage(Text.literal("  §7(" + stacksText + ")"), false);
        player.sendMessage(Text.literal("  §7To craft: §f" + craftingMaterials + " sticks §7+ §f" + craftingMaterials + " coal/charcoal"), false);
        player.sendMessage(Text.literal(""), false);
        player.sendMessage(Text.literal("  Craft more torches and run §6/lightup§r again to continue."), false);

        LightUpMod.LOGGER.info("LightUp task exhausted for {} - {} torches placed, ~{} more needed",
            player.getName().getString(), torchesPlaced, estimatedRemaining);
    }

    /**
     * Formats a torch count as stacks and remainder.
     *
     * @param stacks Number of full stacks
     * @param remainder Extra torches beyond full stacks
     * @return Formatted string like "3 stacks + 12"
     */
    private String formatStacks(int stacks, int remainder) {
        if (stacks == 0) {
            return remainder + " torches";
        } else if (remainder == 0) {
            return stacks + " stack" + (stacks == 1 ? "" : "s");
        } else {
            return stacks + " stack" + (stacks == 1 ? "" : "s") + " + " + remainder;
        }
    }

    /**
     * Cancels the task due to an error condition.
     *
     * <p>Removes the task from ACTIVE_TASKS and logs the cancellation reason.</p>
     *
     * @param reason The reason for cancellation (for logging)
     */
    private void cancel(String reason) {
        ACTIVE_TASKS.remove(playerId);
        LightUpMod.LOGGER.info("LightUp task cancelled for {}: {}", player.getName().getString(), reason);
    }
}
