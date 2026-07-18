package dev.markus.terrarium.gui;

import dev.markus.terrarium.TerrariumClient;
import dev.markus.terrarium.config.TerrariumConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;

/**
 * In-game calibration panel.
 *
 * <p>Deliberately an in-game screen rather than an external window. Minecraft pauses when
 * it loses focus, so a tuner on a second monitor would freeze the very thing being tuned
 * -- you would be adjusting sliders against a still image. Here the world keeps rendering
 * and the head tracker keeps driving the projection, so every slider change is visible
 * immediately in the scene behind the panel.
 *
 * <p>Two overrides make that work: {@link #isPauseScreen()} returns false (the base class
 * returns true), and {@link #extractBackground} is a no-op so the world is not dimmed.
 *
 * <p>Changes apply to the live config only. Nothing reaches disk until Save is pressed,
 * so experimenting cannot destroy a configuration that already worked.
 */
public final class TerrariumTuneScreen extends Screen {

	private static final int PANEL_WIDTH = 190;
	private static final int ROW_HEIGHT = 22;
	private static final int MARGIN = 8;

	public TerrariumTuneScreen() {
		super(Component.literal("Terrarium calibration"));
	}

	@Override
	protected void init() {
		TerrariumConfig config = TerrariumClient.config();

		int x = MARGIN;
		int y = MARGIN + 12;

		// Kept narrow and hard left so the centre of the screen -- where the illusion
		// actually reads -- stays unobstructed while tuning.
		addRenderableWidget(new TuneSlider(x, y, "FOV cheat", 1.0, 4.0,
				() -> TerrariumClient.config().fovScale,
				v -> TerrariumClient.config().fovScale = v));
		y += ROW_HEIGHT;

		addRenderableWidget(new TuneSlider(x, y, "Parallax", 0.0, 0.4,
				() -> TerrariumClient.config().worldScale,
				v -> TerrariumClient.config().worldScale = v));
		y += ROW_HEIGHT;

		addRenderableWidget(new TuneSlider(x, y, "Neutral dist cm", 30.0, 100.0,
				() -> TerrariumClient.config().referenceEyeZCm,
				v -> TerrariumClient.config().referenceEyeZCm = v));
		y += ROW_HEIGHT;

		addRenderableWidget(new TuneSlider(x, y, "Screen W cm", 10.0, 100.0,
				() -> TerrariumClient.config().screenWidthCm,
				v -> TerrariumClient.config().screenWidthCm = v));
		y += ROW_HEIGHT;

		addRenderableWidget(new TuneSlider(x, y, "Screen H cm", 5.0, 60.0,
				() -> TerrariumClient.config().screenHeightCm,
				v -> TerrariumClient.config().screenHeightCm = v));
		y += ROW_HEIGHT;

		addRenderableWidget(new TuneSlider(x, y, "Cull FOV", 70.0, 179.0,
				() -> TerrariumClient.config().cullFrustumFovDegrees,
				v -> TerrariumClient.config().cullFrustumFovDegrees = v));
		y += ROW_HEIGHT + 4;

		addRenderableWidget(Button.builder(
				Component.literal(config.enabled ? "View: ON" : "View: OFF"),
				button -> {
					// Routed through TerrariumClient so the HUD follows, exactly as it
					// does for the F8 key. Setting config.enabled directly here is what
					// left the hand visible in the diorama view.
					boolean next = !TerrariumClient.config().enabled;
					TerrariumClient.setDioramaView(next);
					button.setMessage(Component.literal(next ? "View: ON" : "View: OFF"));
				}).bounds(x, y, PANEL_WIDTH, 20).build());
		y += ROW_HEIGHT;

		addRenderableWidget(Button.builder(
				Component.literal("Save to file"),
				button -> {
					TerrariumClient.config().save();
					button.setMessage(Component.literal("Saved"));
				}).bounds(x, y, PANEL_WIDTH, 20).build());
		y += ROW_HEIGHT;

		addRenderableWidget(Button.builder(
				Component.literal("Reload from file"),
				button -> {
					TerrariumClient.reload();
					// The sliders cache their own positions, so rebuild them from the
					// freshly loaded values rather than leaving stale handles on screen.
					rebuildWidgets();
				}).bounds(x, y, PANEL_WIDTH, 20).build());
	}

	/** Keeps the game running underneath; the base class would pause it. */
	@Override
	public boolean isPauseScreen() {
		return false;
	}

	/** No dimming: the whole point is to watch the unobstructed scene while tuning. */
	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
	}

	/**
	 * A slider over an arbitrary numeric range.
	 *
	 * <p>{@code AbstractSliderButton} works in normalised 0..1, so the range mapping lives
	 * here. Values are pushed straight into the live config on every movement, which is
	 * what makes dragging feel connected to the scene.
	 */
	private static final class TuneSlider extends AbstractSliderButton {

		private final String label;
		private final double min;
		private final double max;
		private final DoubleConsumer setter;

		private TuneSlider(int x, int y, String label, double min, double max,
				DoubleSupplier getter, DoubleConsumer setter) {
			super(x, y, PANEL_WIDTH, 20, Component.empty(),
					(getter.getAsDouble() - min) / (max - min));

			this.label = label;
			this.min = min;
			this.max = max;
			this.setter = setter;

			updateMessage();
		}

		private double actual() {
			return this.min + this.value * (this.max - this.min);
		}

		@Override
		protected void updateMessage() {
			// Locale.ROOT so a German JVM does not print decimal commas, which would not
			// match the dots used everywhere else including the config file.
			setMessage(Component.literal(
					String.format(Locale.ROOT, "%s: %.3f", this.label, actual())));
		}

		@Override
		protected void applyValue() {
			this.setter.accept(actual());
		}
	}
}
