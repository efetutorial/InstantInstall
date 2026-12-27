package instantinstall.screen;

import com.mojang.realmsclient.Unit;
import instantinstall.install.Installer;
import instantinstall.install.Progress;
import instantinstall.modrinth.Project;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.CommonColors;

/** A picture of a mod and a few words about it. Opens the page of the mod. */
final class Card extends Button {

	static final int HEIGHT = 106;
	static final int PADDING = 4;
	private static final int COVER_HEIGHT = 46;
	private static final int LINE_HEIGHT = 11;
	private static final int DESCRIPTION_LINES = 2;
	private static final int BACKGROUND = 0xA0000000; // black that lets the world shine through
	private static final int UNKNOWN_COLOR = 0xFF606060;
	private static final float COVER_BRIGHTNESS = 0.6F; // of the color behind an icon

	private final Project project;
	private final Pictures pictures;
	private final Icon icon;
	private final StringWidget title;
	private final MultiLineTextWidget description;
	private final StringWidget details;

	Card(Project project, int width, Pictures pictures) {
		super(0, 0, width, HEIGHT, Component.literal(project.title()), button -> open(project),
				title -> title.get().append(CommonComponents.NARRATION_SEPARATOR).append(project.description()));
		this.project = project;
		this.pictures = pictures;
		Font font = Minecraft.getInstance().font;
		int textWidth = width - 2 * PADDING;
		icon = new Icon(project, pictures);
		title = new StringWidget(getMessage(), font).setMaxWidth(textWidth);
		description = new MultiLineTextWidget(Component.literal(project.description()).withColor(CommonColors.LIGHTER_GRAY), font)
				.setMaxWidth(textWidth).setMaxRows(DESCRIPTION_LINES);
		details = new StringWidget(details(), font).setMaxWidth(textWidth - ActionButton.WIDTH - PADDING);
	}

	private static void open(Project project) {
		Minecraft minecraft = Minecraft.getInstance();
		minecraft.gui.setScreen(new ProjectScreen(minecraft.gui.screen(), project));
	}

	private Component details() {
		Component text = Installer.progress(project).map(Card::describe).orElseGet(() -> Installer.hasCrashed(project)
				? Component.translatable("instant-install.crashed") : switch (Installer.state(project)) {
			case TURNED_OFF -> Component.translatable("instant-install.turned_off");
			case FAILED -> Component.translatable("instant-install.failed");
			default -> project.isLocal() ? Component.translatable("instant-install.version", project.version())
					: Component.translatable("instant-install.downloads", ProjectList.count(project.downloads()));
		});
		return text.copy().withColor(CommonColors.LIGHT_GRAY);
	}

	private static Component describe(Progress progress) {
		return Component.translatable("instant-install.downloading", Unit.humanReadable(progress.downloaded().sum()), Unit.humanReadable(progress.size()));
	}

	@Override
	protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		graphics.fill(getX(), getY(), getRight(), getBottom(), BACKGROUND);
		extractCover(graphics);
		int iconX = project.cover() == null ? (getWidth() - icon.getWidth()) / 2 : PADDING;
		extract(icon, iconX, (COVER_HEIGHT - icon.getHeight()) / 2, graphics, partialTick);

		int titleY = COVER_HEIGHT + PADDING;
		extract(title, PADDING, titleY, graphics, partialTick);
		extract(description, PADDING, titleY + LINE_HEIGHT, graphics, partialTick);
		details.setMessage(details());
		extract(details, PADDING, HEIGHT - PADDING - (DEFAULT_HEIGHT + details.getHeight()) / 2, graphics, partialTick);
		graphics.outline(getX(), getY(), getWidth(), getHeight(), isHoveredOrFocused() ? CommonColors.WHITE : CommonColors.DARK_GRAY);
	}

	private void extractCover(GuiGraphicsExtractor graphics) {
		int color = project.color() == null ? UNKNOWN_COLOR : ARGB.opaque(project.color());
		graphics.fill(getX(), getY(), getRight(), getY() + COVER_HEIGHT, ARGB.scaleRGB(color, COVER_BRIGHTNESS));
		if (project.cover() != null) pictures.cover(project.cover(), getWidth(), COVER_HEIGHT).extract(graphics, getX(), getY(), getWidth(), COVER_HEIGHT);
	}

	private void extract(AbstractWidget part, int x, int y, GuiGraphicsExtractor graphics, float partialTick) {
		part.setPosition(getX() + x, getY() + y);
		part.extractRenderState(graphics, -1, -1, partialTick); // the parts do not react to the mouse
	}
}
