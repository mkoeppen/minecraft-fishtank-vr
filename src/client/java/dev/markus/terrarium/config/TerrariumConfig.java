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
	public double referenceEyeZCm = 60.0;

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
}
