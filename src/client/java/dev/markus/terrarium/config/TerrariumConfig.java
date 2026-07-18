package dev.markus.terrarium.config;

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
	 * <p>PLACEHOLDER: defaults to a 27" 16:9 panel. Measure your own monitor and
	 * replace these -- the illusion depends on them being accurate.
	 */
	public double screenWidthCm = 59.8;

	/** Physical height of the visible screen area, in centimetres. See {@link #screenWidthCm}. */
	public double screenHeightCm = 33.6;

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
	 * Whether the head-coupled projection is currently active.
	 *
	 * <p>Temporarily defaults to true so the off-axis matrix can be verified without a
	 * keybind existing yet. Flip back to false once the toggle key lands.
	 */
	public boolean enabled = true;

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
}
