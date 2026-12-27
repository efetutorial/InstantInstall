package instantinstall.screen;

import instantinstall.settings.Setting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;

final class SettingsScreen extends Screen {

	private static final int BUTTON_WIDTH = 260;
	private static final int SPACING = 12;
	private static final int DESCRIPTION_SPACING = 4;

	private final Screen parent;

	SettingsScreen(Screen parent) {
		super(Component.translatable("instant-install.settings.title"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this);
		layout.addTitleHeader(title, font);
		LinearLayout settings = layout.addToContents(LinearLayout.vertical().spacing(SPACING));
		for (Setting setting : Setting.values()) {
			String key = "instant-install.settings." + setting.id();
			LinearLayout row = settings.addChild(LinearLayout.vertical().spacing(DESCRIPTION_SPACING));
			row.addChild(CycleButton.onOffBuilder(setting.isOn())
					.create(0, 0, BUTTON_WIDTH, Button.DEFAULT_HEIGHT, Component.translatable(key), (button, on) -> setting.set(on)));
			row.addChild(new MultiLineTextWidget(Component.translatable(key + ".description").withColor(CommonColors.LIGHTER_GRAY), font).setMaxWidth(BUTTON_WIDTH));
		}
		layout.addToFooter(Button.builder(CommonComponents.GUI_DONE, button -> onClose()).build());
		layout.arrangeElements();
		layout.visitWidgets(this::addRenderableWidget);
	}

	@Override
	public void onClose() {
		minecraft.gui.setScreen(parent);
	}
}
