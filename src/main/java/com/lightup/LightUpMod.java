package com.lightup;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Main entry point for the LightUp mod.
 *
 * <p>LightUp is a Fabric mod for Minecraft 1.21.11 that automatically places
 * torches in dark areas around the player to prevent mob spawning. Players can
 * trigger the lighting process via the {@code /lightup} command.</p>
 *
 * <h3>Features</h3>
 * <ul>
 *   <li>Grid-based torch placement algorithm for efficient lighting</li>
 *   <li>Configurable radius (8-128 blocks)</li>
 *   <li>Rate-limited placement to avoid server lag</li>
 *   <li>Progress feedback during operation</li>
 *   <li>Stoppable tasks via {@code /lightup stop}</li>
 * </ul>
 *
 * <h3>Module Structure</h3>
 * <ul>
 *   <li>{@link LightUpMod} - This class. Mod initialization and command registration.</li>
 *   <li>{@link LightUpCommand} - Command handling for /lightup commands.</li>
 *   <li>{@link LightUpTask} - Core algorithm for finding and lighting dark areas.</li>
 * </ul>
 *
 * @author manchesterjm
 * @version 1.0.0
 * @see LightUpCommand
 * @see LightUpTask
 */
public class LightUpMod implements DedicatedServerModInitializer {

    // =========================================================================
    // Constants
    // =========================================================================

    /** Unique identifier for this mod, used in logging and registration. */
    public static final String MOD_ID = "lightup";

    /** Logger instance for mod-wide logging. */
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    // =========================================================================
    // Initialization
    // =========================================================================

    /**
     * Called by Fabric when the dedicated server initializes.
     *
     * <p>Registers the {@code /lightup} command with the server's command
     * dispatcher. The command becomes available to operators after this
     * method completes.</p>
     *
     * <p>This method is called once during server startup. It should not
     * be called manually.</p>
     */
    @Override
    public void onInitializeServer() {
        LOGGER.info("LightUp mod initializing...");

        // Register /lightup command with all subcommands
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            LightUpCommand.register(dispatcher);
        });

        LOGGER.info("LightUp mod initialized!");
    }
}
