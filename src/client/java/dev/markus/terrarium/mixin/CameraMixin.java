package dev.markus.terrarium.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.markus.terrarium.TerrariumClient;
import dev.markus.terrarium.config.TerrariumConfig;
import dev.markus.terrarium.math.OffAxisProjection;
import dev.markus.terrarium.tracking.HeadPose;
import dev.markus.terrarium.tracking.HeadTrackerReceiver;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces Minecraft's symmetric projection with an off-axis (asymmetric) frustum.
 *
 * <h2>Why here and not in GameRenderer</h2>
 * In the 26.x render-state architecture the projection matrix is no longer built inside
 * {@code GameRenderer}. {@code Camera.update} configures a {@link net.minecraft.client.renderer.Projection},
 * {@code Camera.extractRenderState} bakes it into {@code CameraRenderState.projectionMatrix},
 * and {@code GameRenderer.renderLevel} merely copies that field. Injecting at the tail of
 * the extraction means every downstream consumer -- level renderer, entities, particles --
 * sees one consistent matrix. Overwriting GameRenderer's local copy instead would leave
 * anything else reading the render state on the old, symmetric matrix.
 */
@Mixin(Camera.class)
public abstract class CameraMixin {

	@Shadow
	@Final
	private net.minecraft.client.renderer.Projection projection;

	@Shadow
	private float depthFar;

	@Shadow
	public abstract Quaternionf rotation();

	/**
	 * Logs the first successful application, so that "did the injection actually run?"
	 * is answerable from the log rather than from squinting at the screen. A mixin whose
	 * target method is never invoked produces no error at all, which is indistinguishable
	 * from one that is working but subtly wrong.
	 */
	@Unique
	private static boolean terrarium$loggedFirstApply = false;

	@Unique
	private static boolean terrarium$warnedBadEyeZ = false;

	@Inject(method = "extractRenderState", at = @At("TAIL"))
	private void terrarium$applyOffAxisProjection(CameraRenderState cameraState, float cameraEntityPartialTicks, CallbackInfo ci) {
		TerrariumConfig config = TerrariumClient.config();

		if (!config.enabled) {
			return;
		}

		double[] eye = terrarium$currentEye(config);

		if (eye == null) {
			return;
		}

		double eyeX = eye[0];
		double eyeY = eye[1];
		double eyeZ = eye[2];

		// A clamp in the maths keeps a bad value from crashing the render thread, but a
		// silent clamp would leave a mistyped config looking like a rendering bug. Say so
		// once, then carry on.
		if (eyeZ < OffAxisProjection.MIN_EYE_DISTANCE && !terrarium$warnedBadEyeZ) {
			terrarium$warnedBadEyeZ = true;
			LoggerFactory.getLogger("terrarium/projection").warn(
					"Eye distance {} cm is below the {} cm minimum and is being clamped. "
							+ "Check staticTestEyeZ in the config, or the tracker's z output.",
					eyeZ, OffAxisProjection.MIN_EYE_DISTANCE);
		}

		// The window the frustum projects through is the RENDERED AREA, not the panel.
		// Depth bounds come from the projection Minecraft already configured, so render
		// distance and the reversed-Z convention continue to match the rest of the frame.
		double[] area = terrarium$renderAreaCm(config);

		Matrix4f offAxis = OffAxisProjection.create(
				area[0] * config.fovScale, area[1] * config.fovScale,
				eyeX, eyeY, eyeZ,
				this.projection.zNear(), this.projection.zFar(),
				RenderSystem.getDevice().getDeviceInfo().isZZeroToOne());

		cameraState.projectionMatrix.set(offAxis);

		// Shift the eye as well as shear the frustum. Both are required: the frustum alone
		// only skews the image, which reads as a distorted picture rather than as depth.
		// It is the eye actually translating in world space that produces parallax --
		// near things sliding further than far things -- and parallax is what the brain
		// reads as "there is a room behind that glass".
		Vector3f offset = terrarium$eyeOffsetWorld(cameraState.orientation, config, eyeX, eyeY, eyeZ);
		cameraState.pos = cameraState.pos.add(offset.x(), offset.y(), offset.z());

		if (!terrarium$loggedFirstApply) {
			terrarium$loggedFirstApply = true;
			LoggerFactory.getLogger("terrarium/projection").info(
					"Off-axis WROTE: m00={} m11={} m20={} m21={}  eye=({}, {}, {}) cm  zNear={} zFar={}",
					offAxis.m00(), offAxis.m11(), offAxis.m20(), offAxis.m21(),
					eyeX, eyeY, eyeZ,
					this.projection.zNear(), this.projection.zFar());
		}
	}

	/**
	 * The current eye position in cm relative to screen centre, or null if the view should
	 * be left alone.
	 *
	 * <p>Shared by the projection and the cull frustum so the two cannot drift apart. When
	 * they disagreed, geometry was culled against a frustum sitting where the eye was not.
	 */
	@Unique
	private double[] terrarium$currentEye(TerrariumConfig config) {
		if (config.useStaticTestPose) {
			// Verification path: a deliberate, obvious skew that depends on nothing
			// external. See TerrariumConfig#useStaticTestPose.
			return new double[] { config.staticTestEyeX, config.staticTestEyeY, config.staticTestEyeZ };
		}

		HeadTrackerReceiver receiver = TerrariumClient.receiver();

		if (receiver == null) {
			return null;
		}

		HeadPose pose = receiver.current();
		return new double[] { pose.x(), pose.y(), pose.z() };
	}

	/**
	 * The head offset as a world-space vector, converted from centimetres to blocks.
	 *
	 * <p>Expressed in the camera's own frame and rotated into world space using the same
	 * convention as {@code Camera.move}: {@code (right, up, -forwards)} rotated by the
	 * camera orientation.
	 *
	 * <p>Only the DIFFERENCE from {@link TerrariumConfig#referenceEyeZCm} moves the camera
	 * along the view axis. Using the absolute distance instead would park the camera 50
	 * blocks behind where it belongs.
	 */
	@Unique
	private Vector3f terrarium$eyeOffsetWorld(Quaternionfc orientation, TerrariumConfig config,
			double eyeX, double eyeY, double eyeZ) {
		float right = (float) (eyeX * config.worldScale);
		float up = (float) (eyeY * config.worldScale);
		float forwards = (float) ((config.referenceEyeZCm - eyeZ) * config.worldScale);

		return new Vector3f(right, up, -forwards).rotate(orientation);
	}

	/**
	 * Physical size of the area actually being rendered to, in centimetres.
	 *
	 * <p>The configured dimensions describe the whole panel, but the frustum's job is to
	 * project through the region the image really occupies. In fullscreen those coincide;
	 * in a window they do not, and using the panel size there both stretches the scene and
	 * overstates the field of view.
	 *
	 * <p>Derived by converting the configured centimetres into a per-pixel size using the
	 * monitor's resolution, then scaling by the framebuffer size. This keeps the frustum
	 * aspect locked to the render aspect automatically, so the scene cannot stretch
	 * regardless of window shape.
	 */
	@Unique
	private double[] terrarium$renderAreaCm(TerrariumConfig config) {
		Window window = Minecraft.getInstance().getWindow();
		Monitor monitor = window.findBestMonitor();

		if (monitor == null || monitor.currentMode() == null) {
			// No monitor info: assume the window covers the panel. Wrong in a window, but
			// the only assumption available, and correct in the fullscreen case that
			// matters for the illusion.
			return new double[] { config.screenWidthCm, config.screenHeightCm };
		}

		VideoMode mode = monitor.currentMode();

		double cmPerPixelX = config.screenWidthCm / mode.getWidth();
		double cmPerPixelY = config.screenHeightCm / mode.getHeight();

		return new double[] {
				window.getWidth() * cmPerPixelX,
				window.getHeight() * cmPerPixelY,
		};
	}

	/**
	 * Moves the cull frustum's origin to where the eye actually is.
	 *
	 * <p>{@code Camera.update} prepares the cull frustum from the unshifted camera
	 * position, while the render camera is shifted by the head offset. At small parallax
	 * settings the gap is centimetres and harmless, but the tuning panel exposes values
	 * where it becomes several blocks -- enough to cull geometry that is plainly visible.
	 * Widening the frustum's angle does not help, because the error is a translation.
	 */
	@ModifyArg(
			method = "update",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/client/Camera;prepareCullFrustum(Lorg/joml/Matrix4fc;Lorg/joml/Matrix4f;Lnet/minecraft/world/phys/Vec3;)V"),
			index = 2)
	private Vec3 terrarium$offsetCullOrigin(Vec3 cameraPos) {
		TerrariumConfig config = TerrariumClient.config();

		if (!config.enabled) {
			return cameraPos;
		}

		double[] eye = terrarium$currentEye(config);

		if (eye == null) {
			return cameraPos;
		}

		Vector3f offset = terrarium$eyeOffsetWorld(this.rotation(), config, eye[0], eye[1], eye[2]);
		return cameraPos.add(offset.x(), offset.y(), offset.z());
	}

	/**
	 * Widens the culling frustum while the diorama view is active.
	 *
	 * <p>The cull frustum is built separately from the render projection and still assumes
	 * a symmetric, centred view. Once the render frustum is sheared, geometry that is
	 * plainly visible near the screen edges falls outside the cull test and disappears.
	 * Mojang already derives this matrix from a deliberately wider FOV than it renders
	 * with, so widening further is working with the design rather than against it.
	 */
	@ModifyReturnValue(method = "createProjectionMatrixForCulling", at = @At("RETURN"))
	private Matrix4f terrarium$widenCullFrustum(Matrix4f original) {
		TerrariumConfig config = TerrariumClient.config();

		if (!config.enabled) {
			return original;
		}

		Window window = Minecraft.getInstance().getWindow();

		// Mirrors Camera.createProjectionMatrixForCulling, including its NORMAL near/far
		// order -- unlike the render projection, the cull matrix is not reversed-Z.
		return new Matrix4f().perspective(
				(float) Math.toRadians(config.cullFrustumFovDegrees),
				(float) window.getWidth() / window.getHeight(),
				0.05F,
				this.depthFar,
				RenderSystem.getDevice().getDeviceInfo().isZZeroToOne());
	}
}
