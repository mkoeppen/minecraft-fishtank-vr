package dev.markus.terrarium;

import dev.markus.terrarium.config.TerrariumConfig;
import dev.markus.terrarium.gui.TerrariumTuneScreen;
import dev.markus.terrarium.tracking.HeadTrackerReceiver;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client entrypoint for the head-coupled perspective mod.
 *
 * <p>This mod is client-only by design: the off-axis projection and the camera offset are
 * purely a property of how this machine's screen is being looked at. Nothing here is
 * synced, and no server ever needs to know about it.
 */
public final class TerrariumClient implements ClientModInitializer {

	public static final String MOD_ID = "terrarium";
	private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	// Volatile and replaceable: reloading swaps in a whole new instance, and the render
	// thread reads this every frame through config().
	private static volatile TerrariumConfig config = new TerrariumConfig();
	private static HeadTrackerReceiver receiver;

	@Override
	public void onInitializeClient() {
		config = TerrariumConfig.load();

		LOGGER.info("Fish Tank VR initialising (screen {}x{} cm)",
				config.screenWidthCm, config.screenHeightCm);

		receiver = new HeadTrackerReceiver(config);
		receiver.start();

		registerKeys();

		// Deliberately a plain JVM shutdown hook rather than a Fabric lifecycle event:
		// the receive thread is already a daemon, so this only needs to close the socket
		// tidily, and it keeps the startup path free of fabric-api surface.
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			if (receiver != null) {
				receiver.stop();
			}
		}, "terrarium-shutdown"));
	}

	/**
	 * Registers the toggle key and wires it to the diorama view.
	 *
	 * <p>Hiding the HUD also hides the held item: {@code GameRenderer.renderItemInHand}
	 * is gated on {@code isHudHidden}, so the one option covers both. That matters here --
	 * a hand floating in front of a diorama breaks the sense of looking through a window
	 * more than the HUD does.
	 */
	private void registerKeys() {
		KeyMapping toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.terrarium.toggle",
				GLFW.GLFW_KEY_F8,
				KeyMapping.Category.MISC));

		KeyMapping tuneKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.terrarium.tune",
				GLFW.GLFW_KEY_F10,
				KeyMapping.Category.MISC));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			// consumeClick drains the queued presses, so a held key toggles once.
			while (toggleKey.consumeClick()) {
				setDioramaView(!config.enabled);
			}

			while (tuneKey.consumeClick()) {
				// Toggle: pressing it again while open closes the panel rather than
				// stacking screens.
				if (client.gui.screen() instanceof TerrariumTuneScreen) {
					client.gui.setScreen(null);
				} else {
					client.gui.setScreen(new TerrariumTuneScreen());
				}
			}
		});
	}

	/**
	 * Switches the diorama view on or off, keeping the HUD in step.
	 *
	 * <p>The single entry point for this transition. It previously lived inline in the
	 * keybind handler, so the calibration panel's button set the flag without hiding the
	 * HUD -- two routes to the same state producing different results, with a hand left
	 * floating in front of the diorama.
	 *
	 * <p>Hiding the HUD also hides the held item: {@code GameRenderer.renderItemInHand} is
	 * gated on {@code isHudHidden}, so one switch covers both.
	 */
	public static void setDioramaView(boolean active) {
		config.enabled = active;

		Minecraft client = Minecraft.getInstance();

		// Hud exposes only a toggle, not a setter, so drive it towards the state we want
		// rather than assuming which state it starts in.
		if (config.hideHudInDioramaView
				&& client.gui != null
				&& client.gui.hud.isHidden() != active) {
			client.gui.hud.toggle();
		}

		LOGGER.info("Diorama view {}", active ? "ON" : "OFF");
	}

	/**
	 * Re-reads the config file without restarting the game.
	 *
	 * <p>Calibration is iterative -- measure, look, adjust -- and a rebuild per adjustment
	 * makes that loop far too slow to converge on good numbers.
	 *
	 * <p>{@code enabled} is carried over rather than taken from the file: it is live UI
	 * state owned by the toggle key, and having a reload silently switch the view off
	 * mid-calibration would be baffling.
	 */
	public static void reload() {
		boolean wasEnabled = config.enabled;

		TerrariumConfig reloaded = TerrariumConfig.load();
		reloaded.enabled = wasEnabled;
		config = reloaded;

		LOGGER.info("Config reloaded (screen {}x{} cm, scale {}, staticPose={})",
				reloaded.screenWidthCm, reloaded.screenHeightCm,
				reloaded.worldScale, reloaded.useStaticTestPose);
	}

	public static TerrariumConfig config() {
		return config;
	}

	public static HeadTrackerReceiver receiver() {
		return receiver;
	}
}
