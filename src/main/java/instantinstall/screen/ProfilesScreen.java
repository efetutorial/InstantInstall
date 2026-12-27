package instantinstall.screen;

import instantinstall.install.ProfileActions;
import instantinstall.settings.Profiles;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.ScrollableLayout;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;

/** Named lists of mods: a click on a name switches to it. */
final class ProfilesScreen extends Screen {

	private static final int HEADER_HEIGHT = 48;
	private static final int SPACING = 4;
	private static final int NAME_WIDTH = 200;
	private static final int BUTTON_WIDTH = 60;

	private final Screen parent;

	ProfilesScreen(Screen parent) {
		super(Component.translatable("instant-install.profiles.title"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this, HEADER_HEIGHT, HeaderAndFooterLayout.DEFAULT_HEADER_AND_FOOTER_HEIGHT);
		LinearLayout header = layout.addToHeader(LinearLayout.vertical().spacing(SPACING));
		header.defaultCellSetting().alignHorizontallyCenter();
		header.addChild(new StringWidget(title, font));
		addNewProfile(header.addChild(LinearLayout.horizontal().spacing(SPACING)));

		LinearLayout list = LinearLayout.vertical().spacing(SPACING);
		list.addChild(new MultiLineTextWidget(Component.translatable("instant-install.profiles.help").withColor(CommonColors.LIGHTER_GRAY), font)
				.setMaxWidth(NAME_WIDTH + SPACING + BUTTON_WIDTH));
		for (String profile : Profiles.names()) addProfile(list.addChild(LinearLayout.horizontal().spacing(SPACING)), profile);
		layout.addToContents(new ScrollableLayout(minecraft, list, layout.getContentHeight())).setMaxHeight(layout.getContentHeight());
		layout.addToFooter(Button.builder(CommonComponents.GUI_DONE, button -> onClose()).build());
		layout.arrangeElements();
		layout.visitWidgets(this::addRenderableWidget);
	}

	private void addNewProfile(LinearLayout row) {
		Component hint = Component.translatable("instant-install.profiles.name");
		EditBox name = row.addChild(new EditBox(font, NAME_WIDTH, Button.DEFAULT_HEIGHT, hint));
		name.setHint(hint.copy().withColor(CommonColors.GRAY));
		Button save = row.addChild(button("save", () -> ProfileActions.save(name.getValue().strip())));
		save.active = false;
		name.setResponder(text -> save.active = !text.isBlank());
	}

	private void addProfile(LinearLayout row, String profile) {
		row.addChild(Button.builder(Component.literal(profile), button -> ProfileActions.switchTo(profile)).width(NAME_WIDTH).build());
		row.addChild(button("delete", () -> askToDelete(profile)));
	}

	private static Button button(String name, Runnable action) {
		return Button.builder(Component.translatable("instant-install.profiles." + name), button -> action.run()).width(BUTTON_WIDTH).build();
	}

	private void askToDelete(String profile) {
		minecraft.setScreen(new ConfirmScreen(isAgreed -> {
			if (isAgreed) Profiles.delete(profile);
			minecraft.setScreen(this);
		}, Component.translatable("instant-install.profiles.delete.title", profile), Component.translatable("instant-install.profiles.delete.message")));
	}

	@Override
	public void onClose() {
		minecraft.setScreen(parent);
	}
}
