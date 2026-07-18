package dev.markus.terrarium.tracking;

/**
 * An immutable snapshot of the tracked head position, in real-world centimetres,
 * expressed in "screen space":
 *
 * <ul>
 *   <li>{@code x} - horizontal offset from the centre of the screen. Positive = head is to the RIGHT.</li>
 *   <li>{@code y} - vertical offset from the centre of the screen. Positive = head is UP.</li>
 *   <li>{@code z} - perpendicular distance from the screen plane. Always positive; a typical
 *       desk viewing distance is roughly 50-70 cm.</li>
 * </ul>
 *
 * The origin is the centre of the visible screen area, NOT the webcam. The tracker is
 * responsible for compensating for the camera's mounting offset before sending.
 *
 * <p>{@code timestampNanos} is the {@link System#nanoTime()} value at which the packet was
 * received, used to detect a stalled tracker.
 */
public record HeadPose(double x, double y, double z, long timestampNanos) {

	/**
	 * The pose assumed when no tracker data has arrived (or the tracker has gone stale):
	 * centred on the screen at a typical desk viewing distance. With this pose the off-axis
	 * projection degenerates to an ordinary symmetric frustum, so the game looks normal.
	 */
	public static HeadPose defaultPose() {
		return new HeadPose(0.0, 0.0, 60.0, System.nanoTime());
	}

	/** Age of this sample in milliseconds. */
	public double ageMillis() {
		return (System.nanoTime() - timestampNanos) / 1_000_000.0;
	}
}
