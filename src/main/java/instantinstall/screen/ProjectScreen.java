package instantinstall.screen;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import instantinstall.install.Installer;
import instantinstall.install.Installer.State;
import instantinstall.modrinth.Details;
import instantinstall.modrinth.Modrinth;
import instantinstall.modrinth.Project;
import instantinstall.screen.Markdown.Block;
import modinjector.game.Game;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractScrollArea;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.ScrollableLayout;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.FrameLayout;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.layouts.SpacerElement;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;
import org.apache.commons.lang3.StringUtils;

/** The page of a mod or pack: what can be done with it and what Modrinth tells about it. */
public final class ProjectScreen extends Screen {

	private static final int HEADER_HEIGHT = 48;
	private static final int SECTION_SPACING = 8;
	private static final int GAP = 4;
	private static final int COLUMNS = 3;
	private static final int FACT_LINES = 3; // the name and at most two lines of the value
	private static final int THUMBNAIL_HEIGHT = 64;
	private static final int MAX_THUMBNAILS = 12; // a gallery has no limit on Modrinth

	/** @param authors - all of them, the search knows only one */
	private record Page(Details details, String authors, List<Block> description) {}

	private final Screen parent;
	private final Project project;
	private final Pictures pictures = new Pictures(() -> this.layout.arrangeElements());
	private Page page;
	private Component status = Component.translatable("instant-install.loading_page");
	private HeaderAndFooterLayout layout;
	private ScrollableLayout content;
	private Button turnOff;
	private Button remove;

	ProjectScreen(Screen parent, Project project) {
		super(Component.literal(project.title()));
		this.parent = parent;
		this.project = project;
		if (project.isLocal()) status = Component.translatable("instant-install.version", project.version());
		else load();
	}

	private void load() {
		Modrinth.details(project).thenCombineAsync(Modrinth.authors(project), (details, authors) ->
				new Page(details, String.join(", ", authors), Markdown.parse(details.body()))
		).whenCompleteAsync((loaded, error) -> {
			page = loaded;
			if (error != null) status = Problems.describe(error);
			rebuildWidgets();
		}, Game::execute);
	}

	@Override
	protected void init() {
		layout = new HeaderAndFooterLayout(this, HEADER_HEIGHT, HeaderAndFooterLayout.DEFAULT_HEADER_AND_FOOTER_HEIGHT);
		layout.addToHeader(header());
		FrameLayout page = new FrameLayout(0, layout.getContentHeight()); // a short page starts at the top too
		page.addChild(content(ProjectList.rowWidth(width)), page.newChildLayoutSettings().alignVerticallyTop());
		content = layout.addToContents(new ScrollableLayout(minecraft, page, layout.getContentHeight()));
		content.setMaxHeight(layout.getContentHeight());
		LinearLayout footer = layout.addToFooter(LinearLayout.horizontal().spacing(GAP));
		footer.addChild(new ActionButton(project, false));
		turnOff = footer.addChild(button("instant-install.manage.turn_off", () -> Installer.turnOff(project)));
		remove = footer.addChild(button("instant-install.manage.remove", () -> Installer.remove(project)));
		footer.addChild(Button.builder(CommonComponents.GUI_BACK, button -> onClose()).width(ActionButton.WIDTH).build());
		addRenderableOnly(new ProjectList(minecraft, width, layout.getContentHeight(), HEADER_HEIGHT, pictures)); // an empty list is the background
		layout.arrangeElements();
		layout.visitWidgets(this::addRenderableWidget);
	}

	private static Button button(String name, Runnable action) {
		return Button.builder(Component.translatable(name), button -> action.run()).width(ActionButton.WIDTH).build();
	}

	private LayoutElement header() {
		LinearLayout header = LinearLayout.horizontal().spacing(SECTION_SPACING);
		Icon icon = header.addChild(new Icon(project, pictures));
		LinearLayout names = header.addChild(LinearLayout.vertical().spacing(GAP), header.newCellSettings().alignVerticallyMiddle());
		int maxWidth = ProjectList.rowWidth(width) - icon.getWidth() - SECTION_SPACING;
		names.addChild(new MultiLineTextWidget(title, font).setMaxWidth(maxWidth).setMaxRows(1));
		String author = project.author() == null && page != null ? page.authors() : project.author();
		if (author != null) {
			Component text = Component.translatable("instant-install.author", author).withColor(CommonColors.LIGHT_GRAY);
			names.addChild(new MultiLineTextWidget(text, font).setMaxWidth(maxWidth).setMaxRows(1));
		}
		return header;
	}

	private LinearLayout content(int width) {
		LinearLayout result = LinearLayout.vertical().spacing(SECTION_SPACING);
		result.addChild(SpacerElement.width(width));
		result.addChild(new MultiLineTextWidget(Component.literal(project.description()), font).setMaxWidth(width));
		if (page == null) {
			result.addChild(new StringWidget(status.copy().withColor(CommonColors.LIGHT_GRAY), font));
			return result;
		}
		result.addChild(facts(width));
		result.addChild(links(width));
		if (!page.details().gallery().isEmpty()) result.addChild(gallery(width));
		result.addChild(new Description(this, pictures, width).layout(page.description()));
		return result;
	}

	private static int columnWidth(int width) {
		return (width - (COLUMNS - 1) * GAP) / COLUMNS;
	}

	private LayoutElement facts(int width) {
		GridLayout grid = new GridLayout().spacing(GAP);
		for (int column = 0; column < COLUMNS; column++) grid.addChild(SpacerElement.width(columnWidth(width)), 0, column);
		GridLayout.RowHelper cells = grid.createRowHelper(COLUMNS);
		Details details = page.details();
		cells.addChild(fact("downloads", ProjectList.count(project.downloads()), width));
		cells.addChild(fact("followers", ProjectList.count(details.followers()), width));
		cells.addChild(fact("updated", ProjectList.date(project), width));
		cells.addChild(fact("license", details.license().id().replace("LicenseRef-", "").replace('-', ' '), width));
		cells.addChild(fact("categories", details.categories().stream().map(StringUtils::capitalize).collect(Collectors.joining(", ")), width));
		return grid;
	}

	private LayoutElement fact(String name, String value, int width) {
		Component text = Component.translatable("instant-install.fact." + name).withColor(CommonColors.LIGHT_GRAY)
				.append(Component.literal("\n" + value).withColor(CommonColors.WHITE));
		return new MultiLineTextWidget(text, font).setMaxWidth(columnWidth(width)).setMaxRows(FACT_LINES);
	}

	private LayoutElement links(int width) {
		LinearLayout links = LinearLayout.horizontal().spacing(GAP);
		addLink(links, "modrinth", "https://modrinth.com/project/" + project.slug(), width);
		addLink(links, "source", page.details().sourceUrl(), width);
		addLink(links, "issues", page.details().issuesUrl(), width);
		return links;
	}

	private void addLink(LinearLayout links, String name, String url, int width) {
		if (url == null) return;
		Component text = Component.translatable("instant-install.link." + name);
		Links.parse(url).ifPresent(address ->
				links.addChild(Button.builder(text, ConfirmLinkScreen.confirmLink(this, address, false)).width(columnWidth(width)).build()));
	}

	private LayoutElement gallery(int width) {
		return new PictureFlow(page.details().gallery().stream().limit(MAX_THUMBNAILS).map(picture -> {
			String name = Objects.requireNonNullElse(picture.title(), "");
			return new PictureButton(pictures.get(picture.url(), width, THUMBNAIL_HEIGHT), name,
					button -> minecraft.setScreen(new PictureScreen(this, picture.rawUrl(), name)));
		}).toList(), width);
	}

	/** The return from another screen or a new size of the window. */
	@Override
	protected void repositionElements() {
		double[] scroll = new double[1];
		content.visitWidgets(area -> scroll[0] = ((AbstractScrollArea) area).scrollAmount());
		rebuildWidgets();
		content.visitWidgets(area -> ((AbstractScrollArea) area).setScrollAmount(scroll[0]));
	}

	@Override
	public void tick() {
		State state = Installer.state(project);
		turnOff.active = state == State.UP_TO_DATE || state == State.OUTDATED;
		remove.active = state.isInFolder();
	}

	@Override
	public void removed() {
		pictures.releaseTextures();
	}

	@Override
	public void onClose() {
		minecraft.setScreen(parent);
	}
}
