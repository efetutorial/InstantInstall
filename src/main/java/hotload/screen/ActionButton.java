package hotload.screen;

import java.util.Locale;

import hotload.install.Installer;
import hotload.install.Installer.State;
import hotload.modrinth.Project;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;

/** The main thing that can be done with a mod: install, update or turn on. Otherwise it shows the state of the mod. */
final class ActionButton extends Button.Plain {

	static final int WIDTH = 76;
	private static final int BORDER = 1; // of the picture of a button

	private final Project project;

	ActionButton(Project project) {
		super(0, 0, WIDTH, DEFAULT_HEIGHT, Component.empty(), button -> act(project), DEFAULT_NARRATION);
		this.project = project;
		update();
	}

	private static void act(Project project) {
		if (Installer.state(project) == State.TURNED_OFF) Installer.turnOn(project);
		else Installer.install(project);
	}

	private void update() {
		State state = Installer.state(project);
		active = state.isActive();
		setMessage(Installer.progress(project)
				.map(progress -> Component.translatable("hotload.percent", (int) (progress.part() * 100)))
				.orElseGet(() -> Component.translatable("hotload.state." + state.name().toLowerCase(Locale.ROOT))));
	}

	@Override
	protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		update();
		super.extractContents(graphics, mouseX, mouseY, partialTick);
		Installer.progress(project).ifPresent(progress -> {
			int bottom = getBottom() - BORDER;
			int left = getX() + BORDER;
			graphics.fill(left, bottom - 1, left + (int) (progress.part() * (getWidth() - 2 * BORDER)), bottom, CommonColors.WHITE);
		});
		if (active && isHovered()) Installer.prepare(project);
	}
}
