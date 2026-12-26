package hotload.screen;

import hotload.install.Installer;
import hotload.install.Installer.State;
import hotload.modrinth.Project;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** What can be done with a mod of the mods folder. */
final class ManageScreen extends Screen {

	private static final int SPACING = 8;

	private final Screen parent;
	private final Project project;

	ManageScreen(Screen parent, Project project) {
		super(Component.literal(project.title()));
		this.parent = parent;
		this.project = project;
	}

	@Override
	protected void init() {
		HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this);
		layout.addTitleHeader(title, font);
		LinearLayout actions = layout.addToContents(LinearLayout.vertical().spacing(SPACING));
		State state = Installer.state(project);
		if (state == State.OUTDATED) actions.addChild(button("update", () -> Installer.install(project)));
		if (state == State.TURNED_OFF) actions.addChild(button("turn_on", () -> Installer.turnOn(project)));
		else actions.addChild(button("turn_off", () -> Installer.turnOff(project)));
		actions.addChild(button("remove", () -> Installer.remove(project)));
		layout.addToFooter(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose()).build());
		layout.arrangeElements();
		layout.visitWidgets(this::addRenderableWidget);
	}

	private Button button(String name, Runnable action) {
		return Button.builder(Component.translatable("hotload.manage." + name), button -> {
			onClose();
			action.run();
		}).build();
	}

	@Override
	public void onClose() {
		minecraft.gui.setScreen(parent);
	}
}
