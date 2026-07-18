package dev.markus.terrarium.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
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
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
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

		double eyeX;
		double eyeY;
		double eyeZ;

		if (config.useStaticTestPose) {
			// Verification path: a deliberate, obvious skew that depends on nothing
			// external. See TerrariumConfig#useStaticTestPose.
			eyeX = config.staticTestEyeX;
			eyeY = config.staticTestEyeY;
			eyeZ = config.staticTestEyeZ;
		} else {
			HeadTrackerReceiver receiver = TerrariumClient.receiver();

			if (receiver == null) {
				return;
			}

			HeadPose pose = receiver.current();
			eyeX = pose.x();
			eyeY = pose.y();
			eyeZ = pose.z();
		}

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

		// The screen rectangle and the eye position are both in centimetres, so the
		// frustum shape is well defined without converting either to blocks. Depth
		// bounds come from the projection Minecraft already configured, so render
		// distance and the reversed-Z convention continue to match the rest of the frame.
		// fovScale enlarges the notional screen. Applied to both axes so the aspect ratio,
		// and therefore the absence of stretching, is preserved.
		Matrix4f offAxis = OffAxisProjection.create(
				config.screenWidthCm * config.fovScale, config.screenHeightCm * config.fovScale,
				eyeX, eyeY, eyeZ,
				this.projection.zNear(), this.projection.zFar(),
				RenderSystem.getDevice().getDeviceInfo().isZZeroToOne());

		cameraState.projectionMatrix.set(offAxis);

		// Shift the eye as well as shear the frustum. Both are required: the frustum alone
		// only skews the image, which reads as a distorted picture rather than as depth.
		// It is the eye actually translating in world space that produces parallax --
		// near things sliding further than far things -- and parallax is what the brain
		// reads as "there is a room behind that glass".
		terrarium$offsetEye(cameraState, eyeX, eyeY, eyeZ, config);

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
	 * Translates the eye by the head offset, converted from centimetres to blocks.
	 *
	 * <p>The offset is expressed in the camera's own frame and rotated into world space
	 * using the same convention as {@code Camera.move}: {@code (right, up, -forwards)}
	 * rotated by the camera orientation.
	 *
	 * <p>Only the DIFFERENCE from {@link TerrariumConfig#referenceEyeZCm} moves the camera
	 * along the view axis. Using the absolute distance instead would park the camera 60
	 * blocks behind where it belongs.
	 */
	@Unique
	private void terrarium$offsetEye(CameraRenderState cameraState, double eyeX, double eyeY, double eyeZ, TerrariumConfig config) {
		float right = (float) (eyeX * config.worldScale);
		float up = (float) (eyeY * config.worldScale);
		float forwards = (float) ((config.referenceEyeZCm - eyeZ) * config.worldScale);

		Vector3f offset = new Vector3f(right, up, -forwards).rotate(cameraState.orientation);

		cameraState.pos = cameraState.pos.add(offset.x(), offset.y(), offset.z());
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
