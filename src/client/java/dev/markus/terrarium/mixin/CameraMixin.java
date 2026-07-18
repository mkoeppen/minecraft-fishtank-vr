package dev.markus.terrarium.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.markus.terrarium.TerrariumClient;
import dev.markus.terrarium.config.TerrariumConfig;
import dev.markus.terrarium.math.OffAxisProjection;
import dev.markus.terrarium.tracking.HeadPose;
import dev.markus.terrarium.tracking.HeadTrackerReceiver;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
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

		// The screen rectangle and the eye position are both in centimetres, so the
		// frustum shape is well defined without converting either to blocks. Depth
		// bounds come from the projection Minecraft already configured, so render
		// distance and the reversed-Z convention continue to match the rest of the frame.
		Matrix4f offAxis = OffAxisProjection.create(
				config.screenWidthCm, config.screenHeightCm,
				eyeX, eyeY, eyeZ,
				this.projection.zNear(), this.projection.zFar(),
				RenderSystem.getDevice().getDeviceInfo().isZZeroToOne());

		cameraState.projectionMatrix.set(offAxis);
	}
}
