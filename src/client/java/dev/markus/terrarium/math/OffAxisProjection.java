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

	private OffAxisProjection() {
	}

	/**
	 * Builds the asymmetric frustum for a given eye position relative to the screen centre.
	 *
	 * <p>All spatial arguments must share the same unit. Pass either all centimetres or all
	 * Minecraft blocks -- the projection is scale-invariant in the sense that only the
	 * ratios matter, but mixing units will silently produce a wrong frustum.
	 *
	 * @param screenWidth  width of the visible screen area
	 * @param screenHeight height of the visible screen area
	 * @param eyeX         eye offset from screen centre; positive = right
	 * @param eyeY         eye offset from screen centre; positive = up
	 * @param eyeZ         perpendicular eye distance from the screen plane; must be > 0
	 * @param near         near clip plane distance
	 * @param far          far clip plane distance
	 */
	public static Matrix4f create(
			double screenWidth, double screenHeight,
			double eyeX, double eyeY, double eyeZ,
			double near, double far) {

		if (eyeZ <= 0.0) {
			throw new IllegalArgumentException("eyeZ must be positive, got " + eyeZ);
		}

		double halfWidth = screenWidth / 2.0;
		double halfHeight = screenHeight / 2.0;

		// Project the screen rectangle's edges onto the near plane, as seen from the eye.
		// The eye offset enters with a minus sign: moving the head right shifts the whole
		// window left in eye space, which is what shears the frustum.
		double scale = near / eyeZ;

		double left = (-halfWidth - eyeX) * scale;
		double right = (halfWidth - eyeX) * scale;
		double bottom = (-halfHeight - eyeY) * scale;
		double top = (halfHeight - eyeY) * scale;

		return new Matrix4f().setFrustum(
				(float) left, (float) right,
				(float) bottom, (float) top,
				(float) near, (float) far);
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
