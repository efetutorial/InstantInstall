package hotload.screen;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

import hotload.install.Installer;
import hotload.install.Installer.State;
import hotload.modrinth.Project;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;

final class ProjectList extends ContainerObjectSelectionList<ProjectList.Row> {

	private static final int ROW_WIDTH = 340;
	private static final int ROW_HEIGHT = 36;
	private static final int SIDE_SPACE = 20; // for the scrollbar in a narrow window
	private static final int ICON_SIZE = 32;
	private static final int GAP = 4;
	private static final int LINE_HEIGHT = 11;
	private static final int BUTTON_WIDTH = 76;

	ProjectList(Minecraft minecraft, int width, int height, int y) {
		super(minecraft, width, height, y, ROW_HEIGHT);
	}

	void show(List<Project> projects) {
		replaceEntries(projects.stream().map(Row::new).toList());
		setScrollAmount(0);
	}

	@Override
	public int getRowWidth() {
		return Math.min(ROW_WIDTH, width - 2 * SIDE_SPACE);
	}

	final class Row extends ContainerObjectSelectionList.Entry<Row> {

		private final Project project;
		private final Component details;
		private final Button button;

		Row(Project project) {
			this.project = project;
			String downloads = NumberFormat.getCompactNumberInstance(Locale.ENGLISH, NumberFormat.Style.SHORT).format(project.downloads());
			Component fact = project.isLocal() ? Component.translatable("hotload.version", project.version())
					: Component.translatable("hotload.downloads", downloads);
			details = project.author() == null ? fact : Component.translatable("hotload.author", project.author(), fact);
			button = Button.builder(Component.empty(), pressed -> act()).width(BUTTON_WIDTH).build();
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float partialTick) {
			int x = getContentX();
			int y = getContentY();
			graphics.blit(RenderPipelines.GUI_TEXTURED, Icons.get(project).textureLocation(), x, y, 0, 0, ICON_SIZE, ICON_SIZE, ICON_SIZE, ICON_SIZE);

			int buttonX = getContentRight() - BUTTON_WIDTH;
			int textX = x + ICON_SIZE + GAP;
			int textWidth = buttonX - GAP - textX;
			extractLine(graphics, project.title(), textX, y + 1, textWidth, CommonColors.WHITE);
			extractLine(graphics, details.getString(), textX, y + 1 + LINE_HEIGHT, textWidth, CommonColors.GRAY);
			extractLine(graphics, project.description(), textX, y + 1 + 2 * LINE_HEIGHT, textWidth, CommonColors.GRAY);

			State state = Installer.state(project);
			button.setMessage(Component.translatable("hotload.state." + state.name().toLowerCase(Locale.ROOT)));
			button.active = state.isActive();
			button.setPosition(buttonX, getContentYMiddle() - button.getHeight() / 2);
			button.extractRenderState(graphics, mouseX, mouseY, partialTick);
			if (button.active && button.isHovered()) Installer.prepare(project);
		}

		private void act() {
			if (Installer.state(project).isInFolder()) minecraft.gui.setScreen(new ManageScreen(minecraft.gui.screen(), project));
			else Installer.install(project);
		}

		private void extractLine(GuiGraphicsExtractor graphics, String text, int x, int y, int width, int color) {
			Font font = minecraft.font;
			boolean fits = font.width(text) <= width;
			String line = fits ? text : font.plainSubstrByWidth(text, width - font.width("...")).stripTrailing() + "...";
			graphics.text(font, line, x, y, color);
		}

		@Override
		public List<? extends GuiEventListener> children() {
			return List.of(button);
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return List.of(button);
		}
	}
}
