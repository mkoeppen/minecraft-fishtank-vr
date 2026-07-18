package dev.markus.terrarium.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Configuration for the head-coupled perspective.
 *
 * <p>The screen dimensions are the single most important values here: they define the
 * physical window that the off-axis frustum projects through. If they are wrong, the
 * 3D illusion is visibly skewed -- objects will appear to shear as the head moves.
 * Measure the VISIBLE image area, excluding the bezel.
 */
public final class TerrariumConfig {

	/**
	 * UDP port the head tracker sends to, on localhost.
	 * Must match PORT in tracker/head_tracker.py.
	 */
	public int udpPort = 5005;

	/**
	 * Physical width of the visible screen area, in centimetres.
	 *
	 * <p>Set for the 15" 1920x1080 laptop panel, taken from its EDID rather than a tape
	 * measure. 34x19 gives a ratio of 1.789 against the render aspect of 1.778, so the
	 * two agree to within EDID's 1 cm rounding.
	 *
	 * <p>These MUST stay consistent with the aspect ratio actually being rendered. A
	 * mismatch does not fail loudly -- it silently stretches the scene, which is easy to
	 * misread as a bug in the projection maths.
	 */
	public double screenWidthCm = 34.0;

	/** Physical height of the visible screen area, in centimetres. See {@link #screenWidthCm}. */
	public double screenHeightCm = 19.0;

	/**
	 * Widens the frustum beyond what the screen geometry actually justifies.
	 *
	 * <p>1.0 is physically correct: the frustum matches the real screen exactly. Larger
	 * values pretend the screen is bigger than it is, which widens the field of view.
	 *
	 * <p>This is a deliberate cheat, and it costs something real. The whole illusion rests
	 * on the rendered angles matching the angles your eye actually subtends; at 2.0 the
	 * scene shows twice the angular extent the window can truly reveal, so the sense of
	 * looking THROUGH the screen weakens into looking AT a moving picture. It exists
	 * because the geometrically honest field of view on a 15" panel at arm's length is
	 * about 21 degrees, which is uncomfortably narrow for actually playing.
	 *
	 * <p>The real fix is a bigger screen, not this number.
	 */
	public double fovScale = 1.0;

	/**
	 * How many Minecraft blocks one centimetre of real-world space maps to.
	 *
	 * <p>This sets the "scale of the world behind the glass". At 0.05 the diorama reads
	 * as a small tabletop model; larger values make the world feel life-sized but also
	 * amplify head motion, which exaggerates any tracker jitter.
	 */
	public double worldScale = 0.05;

	/**
	 * Treat tracker data older than this as stale and fall back to the centred default
	 * pose. Guards against the illusion freezing at a random offset if the tracker
	 * process dies mid-session.
	 */
	public double staleAfterMillis = 500.0;

	/**
	 * Whether the head-coupled projection is currently active. Toggled with F8.
	 *
	 * <p>Starts off so the game looks normal until deliberately switched into the diorama
	 * view -- the projection is disorienting if it appears unannounced.
	 */
	public boolean enabled = false;

	/**
	 * Use a fixed, hardcoded eye offset instead of live tracker data.
	 *
	 * <p>This is the verification step: a static but clearly asymmetric frustum proves the
	 * injection point is reached and actually controls what is drawn, without any
	 * dependency on the webcam, the tracker process or the network. If the view does not
	 * visibly skew with this on, the problem is the mixin -- not the tracking.
	 */
	public boolean useStaticTestPose = true;

	/** The fixed eye offset used when {@link #useStaticTestPose} is set, in cm. */
	public double staticTestEyeX = 20.0;
	public double staticTestEyeY = 0.0;
	public double staticTestEyeZ = 60.0;

	/** Hide the HUD and the held item while the diorama view is active. */
	public boolean hideHudInDioramaView = true;

	/**
	 * The eye distance treated as "neutral", in cm. Only the difference between the
	 * measured distance and this value moves the camera forwards or backwards, so this is
	 * effectively where you normally sit. Set it to your habitual viewing distance.
	 */
	public double referenceEyeZCm = 50.0;

	/**
	 * Field of view, in degrees, used for the culling frustum while the diorama view is
	 * active.
	 *
	 * <p>An off-axis frustum points somewhere Minecraft's culling maths does not expect, so
	 * blocks near the edges get discarded as "off screen" and pop out of existence. Rather
	 * than disable culling outright, this widens it: Mojang already computes the cull
	 * frustum from a deliberately generous FOV, so there is a clean seam to widen.
	 *
	 * <p>120 degrees covers a large head excursion with margin. Raising it costs rendering
	 * work (more chunks survive culling); lowering it risks blocks vanishing at the edges
	 * exactly when you lean far enough for the effect to matter most.
	 */
	public double cullFrustumFovDegrees = 120.0;

	/**
	 * Suppress view bobbing and damage tilt while the diorama view is active.
	 *
	 * <p>Both are applied by multiplying into the projection matrix, which makes the
	 * "window" itself wobble. A window that moves is not a window -- the illusion depends
	 * on the screen rectangle being fixed in space.
	 */
	public boolean suppressViewBob = true;

	// ----------------------------------------------------------------------------------
	// Persistence
	// ----------------------------------------------------------------------------------

	private static final Logger LOGGER = LoggerFactory.getLogger("terrarium/config");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("terrarium.json");
	}

	/**
	 * Loads the config, writing a default file if none exists.
	 *
	 * <p>Never throws: a broken or hand-edited file falls back to defaults rather than
	 * preventing the game from starting. Calibrating this mod means editing these numbers
	 * repeatedly, so a typo needs to be survivable.
	 */
	public static TerrariumConfig load() {
		Path file = path();

		if (!Files.exists(file)) {
			TerrariumConfig fresh = new TerrariumConfig();
			fresh.save();
			LOGGER.info("Wrote default config to {}", file);
			return fresh;
		}

		try (Reader reader = Files.newBufferedReader(file)) {
			TerrariumConfig loaded = GSON.fromJson(reader, TerrariumConfig.class);

			if (loaded == null) {
				LOGGER.warn("Config at {} was empty; using defaults", file);
				return new TerrariumConfig();
			}

			LOGGER.info("Loaded config from {} (screen {}x{} cm, scale {})",
					file, loaded.screenWidthCm, loaded.screenHeightCm, loaded.worldScale);
			return loaded;
		} catch (Exception e) {
			LOGGER.error("Could not read config at {}; using defaults", file, e);
			return new TerrariumConfig();
		}
	}

	public void save() {
		Path file = path();

		try {
			Files.createDirectories(file.getParent());

			try (Writer writer = Files.newBufferedWriter(file)) {
				GSON.toJson(this, writer);
			}
		} catch (IOException e) {
			LOGGER.error("Could not write config to {}", file, e);
		}
	}
}
