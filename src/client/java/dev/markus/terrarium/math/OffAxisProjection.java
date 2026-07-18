package dev.markus.terrarium.math;

import org.joml.Matrix4f;

/**
 * Off-axis (asymmetric frustum) projection, after Robert Kooima,
 * "Generalized Perspective Projection" (2008).
 *
 * <p>This is the heart of the illusion. An ordinary perspective projection is symmetric:
 * the frustum is centred on the view axis, so moving the camera sideways slides the whole
 * world past you like a tracking shot. That is NOT head-coupled perspective.
 *
 * <p>What we want instead is for the screen to behave like a fixed window cut into the
 * wall. The window stays put in world space; only the eye moves. That means the frustum
 * must be sheared -- as the head moves right, the left edge of the frustum opens up and
 * the right edge closes in. The apex stays at the eye, the base stays pinned to the screen
 * rectangle. That asymmetry is exactly what sells the depth, and it is why simply rotating
 * or translating a normal camera cannot reproduce the effect.
 *
 * <h2>Coordinate convention</h2>
 * The screen is treated as a rectangle centred on the origin, lying in the XY plane, with
 * the viewer at positive Z. The general Kooima formulation also handles arbitrarily
 * oriented screens via a rotation matrix built from the screen corners; that generality is
 * unnecessary here because the monitor is a fixed, axis-aligned rectangle in front of the
 * player, so the rotation term collapses to the identity and drops out. Minecraft's own
 * camera continues to supply the view rotation.
 */
public final class OffAxisProjection {

	/**
	 * Smallest eye distance the frustum will be built for, in the same unit as the screen
	 * dimensions. Below this the frustum degenerates and the projection stops being
	 * meaningful; no real head is 1 cm from the glass.
	 */
	public static final double MIN_EYE_DISTANCE = 1.0;

	private OffAxisProjection() {
	}

	/**
	 * Builds the asymmetric frustum for a given eye position relative to the screen centre.
	 *
	 * <p>All spatial arguments must share the same unit. Pass either all centimetres or all
	 * Minecraft blocks -- the projection is scale-invariant in the sense that only the
	 * ratios matter, but mixing units will silently produce a wrong frustum.
	 *
	 * <h2>Reversed-Z</h2>
	 * Minecraft uses a reversed depth buffer. {@code Projection.getMatrix} passes the FAR
	 * distance as JOML's near argument and the NEAR distance as its far argument -- look at
	 * the deliberately swapped locals at the top of that method. This routine mirrors that
	 * swap exactly, so the depth mapping matches what the rest of the renderer expects.
	 * Passing the values in the intuitive order instead produces a scene that is sorted
	 * back-to-front and looks inside-out.
	 *
	 * <p>Because {@code setFrustum} takes its edge extents on the plane given as its first
	 * depth argument -- which under the swap is {@code zFar}, not {@code zNear} -- the
	 * extents below are computed at that same distance. Getting this pairing wrong changes
	 * the effective field of view rather than failing loudly, so it is worth checking on
	 * screen rather than only by reading.
	 *
	 * @param screenWidth  width of the visible screen area
	 * @param screenHeight height of the visible screen area
	 * @param eyeX         eye offset from screen centre; positive = right
	 * @param eyeY         eye offset from screen centre; positive = up
	 * @param eyeZ         perpendicular eye distance from the screen plane; must be > 0
	 * @param zNear        near clip distance, in Minecraft's normal sense (e.g. 0.05)
	 * @param zFar         far clip distance, in Minecraft's normal sense (e.g. depthFar)
	 * @param zZeroToOne   depth range of the graphics device; take this from
	 *                     {@code RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()}
	 */
	public static Matrix4f create(
			double screenWidth, double screenHeight,
			double eyeX, double eyeY, double eyeZ,
			double zNear, double zFar,
			boolean zZeroToOne) {

		// Clamped rather than rejected. This runs once per frame on the render thread, so
		// throwing here would turn a bad config value into a crash rather than a strange
		// image -- a wildly disproportionate failure for a mistyped number. Callers that
		// care about the distinction should check the value themselves and report it;
		// see CameraMixin, which warns once when it has to correct one.
		double safeEyeZ = Math.max(eyeZ, MIN_EYE_DISTANCE);

		double halfWidth = screenWidth / 2.0;
		double halfHeight = screenHeight / 2.0;

		// The plane the frustum extents are measured on. Under the reversed-Z swap this is
		// zFar, because that is what gets handed to setFrustum's first depth argument.
		double extentPlane = zFar;

		// Project the screen rectangle's edges onto that plane, as seen from the eye.
		// The eye offset enters with a minus sign: moving the head right shifts the whole
		// window left in eye space, which is what shears the frustum.
		double scale = extentPlane / safeEyeZ;

		double left = (-halfWidth - eyeX) * scale;
		double right = (halfWidth - eyeX) * scale;
		double bottom = (-halfHeight - eyeY) * scale;
		double top = (halfHeight - eyeY) * scale;

		return new Matrix4f().setFrustum(
				(float) left, (float) right,
				(float) bottom, (float) top,
				(float) zFar, (float) zNear, // swapped: reversed-Z, as above
				zZeroToOne);
	}

	/**
	 * The vertical field of view, in degrees, that a symmetric projection would need in
	 * order to match this frustum's extent at the given eye distance.
	 *
	 * <p>Only useful for diagnostics and for sanity-checking the configured screen size:
	 * if this reports something wildly unlike your normal in-game FOV at a typical viewing
	 * distance, the configured screen dimensions are probably wrong.
	 */
	public static double equivalentVerticalFovDegrees(double screenHeight, double eyeZ) {
		return Math.toDegrees(2.0 * Math.atan((screenHeight / 2.0) / eyeZ));
	}
}
