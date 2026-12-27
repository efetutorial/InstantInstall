package hotload.screen;

import java.text.NumberFormat;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.List;
import java.util.Locale;

import com.mojang.realmsclient.Unit;
import hotload.install.Installer;
import hotload.install.Progress;
import hotload.modrinth.Project;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.CommonColors;

final class ProjectList extends ContainerObjectSelectionList<ProjectList.Row> {

	private static final int MAX_ROW_WIDTH = 360;
	private static final int ROW_HEIGHT = 50;
	private static final int SIDE_SPACE = 20; // for the scrollbar in a narrow window
	private static final int GAP = 6;
	private static final int LINE_SPACING = 3;
	private static final int DESCRIPTION_LINES = 2;

	private final Pictures icons;

	ProjectList(Minecraft minecraft, int width, int height, int y, Pictures icons) {
		super(minecraft, width, height, y, ROW_HEIGHT);
		this.icons = icons;
	}

	/** @param areInstalled - whether the player looks at own mods and may want to turn them off */
	void show(List<Project> projects, boolean areInstalled) {
		replaceEntries(projects.stream().map(project -> new Row(project, areInstalled)).toList());
		setScrollAmount(0);
	}

	static int rowWidth(int screenWidth) {
		return Math.min(MAX_ROW_WIDTH, screenWidth - 2 * SIDE_SPACE);
	}

	/** Such as 1.2M. */
	static String count(long number) {
		NumberFormat format = NumberFormat.getCompactNumberInstance(Locale.ENGLISH, NumberFormat.Style.SHORT);
		format.setMaximumFractionDigits(1);
		return format.format(number);
	}

	/** When the last version came out, such as Dec 27, 2026. */
	static String date(Project project) {
		return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.ENGLISH).withZone(ZoneId.systemDefault()).format(project.updated());
	}

	@Override
	public int getRowWidth() {
		return rowWidth(width);
	}

	final class Row extends ContainerObjectSelectionList.Entry<Row> {

		private final Summary summary;
		private final ActionButton action;

		Row(Project project, boolean isInstalled) {
			action = new ActionButton(project, isInstalled);
			summary = new Summary(project, getRowWidth() - 2 * CONTENT_PADDING - GAP - ActionButton.WIDTH);
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float partialTick) {
			summary.setPosition(getContentX(), getContentY());
			summary.extractRenderState(graphics, mouseX, mouseY, partialTick);
			action.setPosition(getContentRight() - action.getWidth(), getContentYMiddle() - action.getHeight() / 2);
			action.extractRenderState(graphics, mouseX, mouseY, partialTick);
		}

		@Override
		public List<? extends GuiEventListener> children() {
			return List.of(summary, action);
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return List.of(summary, action);
		}
	}

	/** Opens the page of the mod. */
	private final class Summary extends Button {

		private static final int PADDING = 2;

		private final Project project;
		private final StringWidget details;
		private final LinearLayout layout = LinearLayout.horizontal().spacing(GAP);

		Summary(Project project, int width) {
			super(0, 0, width, ROW_HEIGHT - 2 * Row.CONTENT_PADDING, Component.literal(project.title()),
					button -> minecraft.gui.setScreen(new ProjectScreen(minecraft.gui.screen(), project)),
					title -> title.get().append(CommonComponents.NARRATION_SEPARATOR).append(project.description()));
			this.project = project;
			Icon icon = layout.addChild(new Icon(project, icons));
			int textWidth = width - 2 * PADDING - icon.getWidth() - GAP;
			LinearLayout text = layout.addChild(LinearLayout.vertical().spacing(LINE_SPACING));
			text.addChild(new StringWidget(title(), minecraft.font).setMaxWidth(textWidth));
			text.addChild(new MultiLineTextWidget(Component.literal(project.description()).withColor(CommonColors.LIGHTER_GRAY), minecraft.font)
					.setMaxWidth(textWidth).setMaxRows(DESCRIPTION_LINES));
			details = text.addChild(new StringWidget(details(), minecraft.font).setMaxWidth(textWidth));
			layout.arrangeElements();
		}

		private Component title() {
			MutableComponent title = Component.literal(project.title());
			if (project.author() == null) return title;
			return title.append(" ").append(Component.translatable("hotload.author", project.author()).withColor(CommonColors.LIGHT_GRAY));
		}

		private Component details() {
			Component text = Installer.progress(project).map(Summary::describe).orElseGet(() -> switch (Installer.state(project)) {
				case TURNED_OFF -> Component.translatable("hotload.turned_off");
				case FAILED -> Component.translatable("hotload.failed");
				default -> project.isLocal() ? Component.translatable("hotload.version", project.version())
						: Component.translatable("hotload.details", count(project.downloads()), date(project));
			});
			return text.copy().withColor(CommonColors.LIGHT_GRAY);
		}

		private static Component describe(Progress progress) {
			return Component.translatable("hotload.downloading", Unit.humanReadable(progress.downloaded().sum()), Unit.humanReadable(progress.size()));
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			if (isHoveredOrFocused()) graphics.outline(getX(), getY(), getWidth(), getHeight(), isFocused() ? CommonColors.WHITE : CommonColors.GRAY);
			details.setMessage(details());
			layout.setPosition(getX() + PADDING, getY() + PADDING);
			layout.visitWidgets(widget -> widget.extractRenderState(graphics, mouseX, mouseY, partialTick));
		}
	}
}
