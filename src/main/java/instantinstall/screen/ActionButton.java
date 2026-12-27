package instantinstall.screen;

import java.util.Locale;

import instantinstall.install.Installer;
import instantinstall.install.Installer.State;
import instantinstall.modrinth.Project;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;

/** The main thing that can be done with a mod: install, update or turn on. Otherwise it shows the state of the mod. */
final class ActionButton extends Button.Plain {

	static final int WIDTH = 76;
	private static final int BORDER = 1; // of the picture of a button

	private final Project project;
	private final boolean turnsOff;

	/** @param turnsOff - whether it turns off a mod that needs nothing else */
	ActionButton(Project project, boolean turnsOff) {
		super(0, 0, WIDTH, DEFAULT_HEIGHT, Component.empty(), button -> act(project), DEFAULT_NARRATION);
		this.project = project;
		this.turnsOff = turnsOff;
		update();
	}

	private static void act(Project project) {
		switch (Installer.state(project)) {
			case TURNED_OFF -> Installer.turnOn(project);
			case UP_TO_DATE -> Installer.turnOff(project);
			default -> Installer.install(project);
		}
	}

	private void update() {
		State state = Installer.state(project);
		boolean canTurnOff = turnsOff && state == State.UP_TO_DATE;
		active = state.isActive() || canTurnOff;
		setMessage(Installer.progress(project)
				.map(progress -> Component.translatable("instant-install.percent", (int) (progress.part() * 100)))
				.orElseGet(() -> Component.translatable(canTurnOff ? "instant-install.manage.turn_off" : "instant-install.state." + state.name().toLowerCase(Locale.ROOT))));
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
