package dev.markus.terrarium;

import dev.markus.terrarium.config.TerrariumConfig;
import dev.markus.terrarium.tracking.HeadTrackerReceiver;
import net.fabricmc.api.ClientModInitializer;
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

	private static final TerrariumConfig CONFIG = new TerrariumConfig();
	private static HeadTrackerReceiver receiver;

	@Override
	public void onInitializeClient() {
		LOGGER.info("Fish Tank VR initialising (screen {}x{} cm)",
				CONFIG.screenWidthCm, CONFIG.screenHeightCm);

		receiver = new HeadTrackerReceiver(CONFIG);
		receiver.start();

		// Deliberately a plain JVM shutdown hook rather than a Fabric lifecycle event:
		// the receive thread is already a daemon, so this only needs to close the socket
		// tidily, and it keeps the startup path free of fabric-api surface.
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			if (receiver != null) {
				receiver.stop();
			}
		}, "terrarium-shutdown"));
	}

	public static TerrariumConfig config() {
		return CONFIG;
	}

	public static HeadTrackerReceiver receiver() {
		return receiver;
	}
}
