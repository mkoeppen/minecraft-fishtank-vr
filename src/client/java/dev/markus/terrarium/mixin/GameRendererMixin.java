package dev.markus.terrarium.mixin;

import dev.markus.terrarium.TerrariumClient;
import dev.markus.terrarium.config.TerrariumConfig;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Keeps the virtual window still.
 *
 * <p>{@code GameRenderer.renderLevel} folds view bobbing and damage tilt into the
 * projection matrix by multiplying it with a pose stack. For ordinary play that sells
 * footsteps and getting hit. For head-coupled perspective it is actively destructive: the
 * screen is supposed to be a fixed window onto a scene, and a window that sways is just a
 * wobbling picture. The parallax cue and the bobbing cue fight each other, and the
 * illusion loses.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {

	@Redirect(
			method = "renderLevel",
			at = @At(
					value = "INVOKE",
					target = "Lorg/joml/Matrix4f;mul(Lorg/joml/Matrix4fc;)Lorg/joml/Matrix4f;"))
	private Matrix4f terrarium$skipViewBob(Matrix4f projectionMatrix, Matrix4fc bobPose) {
		TerrariumConfig config = TerrariumClient.config();

		if (config.enabled && config.suppressViewBob) {
			// Return the projection untouched -- this also drops the damage tilt, which is
			// deliberate: it is the same kind of camera shake and equally disruptive here.
			return projectionMatrix;
		}

		return projectionMatrix.mul(bobPose);
	}
}
