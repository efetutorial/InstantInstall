package hotload.screen;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import hotload.install.Installer;
import hotload.install.Installer.State;
import hotload.modrinth.Modrinth;
import hotload.modrinth.Project;
import hotload.modrinth.Sorting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;

/** Search on Modrinth with a list of the found mods. */
public final class InstallerScreen extends Screen {

	private static final int HEADER_HEIGHT = 48;
	private static final int HEADER_SPACING = 4;
	private static final int FOOTER_SPACING = 4;
	private static final int FOOTER_BUTTON_WIDTH = 68; // three of them and the wide one fit into the narrowest window, 320
	private static final int SHOW_WIDTH = 100;
	private static final int SEARCH_WIDTH = 200;
	private static final int SORTING_WIDTH = 110;
	private static final int SEARCH_DELAY_TICKS = 6; // 0.3 s, so that not every letter is a request

	private final Screen parent;
	private String query = "";
	private Sorting sorting = Sorting.DOWNLOADS;
	private boolean showsInstalled;
	private CompletableFuture<List<Project>> installed;
	private List<Project> projects = List.of();
	private Component status = Component.empty();
	private int ticksToSearch = 1;
	private int searches;
	private final Pictures icons = new Pictures(() -> {});
	private ProjectList list;
	private Button updateAll;

	public InstallerScreen(Screen parent) {
		super(Component.translatable("hotload.title"));
		this.parent = parent;
		Installer.refresh();
	}

	@Override
	protected void init() {
		HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this, HEADER_HEIGHT, HeaderAndFooterLayout.DEFAULT_HEADER_AND_FOOTER_HEIGHT);
		LinearLayout header = layout.addToHeader(LinearLayout.vertical().spacing(HEADER_SPACING));
		header.defaultCellSetting().alignHorizontallyCenter();
		header.addChild(new StringWidget(title, font));
		LinearLayout filters = header.addChild(LinearLayout.horizontal().spacing(HEADER_SPACING));
		EditBox search = filters.addChild(new EditBox(font, SEARCH_WIDTH, Button.DEFAULT_HEIGHT, Component.translatable("hotload.search")));
		search.setHint(Component.translatable("hotload.search").withColor(CommonColors.GRAY));
		search.setValue(query);
		search.setResponder(this::searchLater);
		updateAll = Button.builder(Component.translatable("hotload.update_all"), button -> Installer.updateAll(projects)).width(SORTING_WIDTH).build();
		if (showsInstalled) filters.addChild(updateAll);
		else filters.addChild(CycleButton.builder(Sorting::label, sorting)
				.withValues(Sorting.values())
				.create(0, 0, SORTING_WIDTH, Button.DEFAULT_HEIGHT, Component.translatable("hotload.sorting"), (button, value) -> {
					sorting = value;
					search();
				}));
		list = layout.addToContents(new ProjectList(minecraft, width, layout.getContentHeight(), layout.getHeaderHeight(), icons));
		list.show(projects);
		LinearLayout footer = layout.addToFooter(LinearLayout.horizontal().spacing(FOOTER_SPACING));
		footer.addChild(CycleButton.booleanBuilder(Component.translatable("hotload.show.installed"), Component.translatable("hotload.show.all"), showsInstalled)
				.create(0, 0, SHOW_WIDTH, Button.DEFAULT_HEIGHT, Component.translatable("hotload.show"), (button, value) -> {
					showsInstalled = value;
					installed = null; // look again
					rebuildWidgets();
					search();
				}));
		footer.addChild(Button.builder(Component.translatable("hotload.profiles"), button -> minecraft.gui.setScreen(new ProfilesScreen(this)))
				.width(FOOTER_BUTTON_WIDTH).build());
		footer.addChild(Button.builder(Component.translatable("hotload.settings"), button -> minecraft.gui.setScreen(new SettingsScreen(this)))
				.width(FOOTER_BUTTON_WIDTH).build());
		footer.addChild(Button.builder(CommonComponents.GUI_DONE, button -> onClose()).width(FOOTER_BUTTON_WIDTH).build());

		layout.arrangeElements();
		layout.visitWidgets(this::addRenderableWidget);
		setInitialFocus(search);
	}

	private void searchLater(String text) {
		if (text.equals(query)) return;
		query = text;
		ticksToSearch = SEARCH_DELAY_TICKS;
	}

	@Override
	public void tick() {
		updateAll.active = projects.stream().anyMatch(project -> Installer.state(project) == State.OUTDATED);
		if (ticksToSearch > 0 && --ticksToSearch == 0) search();
	}

	private void search() {
		int number = ++searches;
		show(List.of(), Component.translatable("hotload.searching"));
		(showsInstalled ? findInstalled() : Modrinth.search(query, sorting)).whenCompleteAsync((found, error) -> {
			if (number != searches) return; // the text has changed since then
			if (error != null) show(List.of(), Problems.describe(error));
			else show(found, Component.translatable("hotload.nothing_found"));
		}, minecraft);
	}

	private CompletableFuture<List<Project>> findInstalled() {
		String text = query.toLowerCase(Locale.ROOT);
		if (installed == null) installed = Installer.installed();
		return installed.thenApply(mods -> mods.stream()
				.filter(mod -> mod.title().toLowerCase(Locale.ROOT).contains(text))
				.sorted(Comparator.comparing(Project::title, String.CASE_INSENSITIVE_ORDER)).toList());
	}

	@Override
	public void onFilesDrop(List<Path> files) {
		Installer.drop(files, mods -> {
			searches++; // a running search must not replace them
			show(mods, Component.translatable("hotload.nothing_found"));
		});
	}

	private void show(List<Project> found, Component statusWhenEmpty) {
		projects = found;
		status = statusWhenEmpty;
		list.show(found);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		if (projects.isEmpty()) graphics.centeredText(font, status, width / 2, list.getY() + list.getHeight() / 2, CommonColors.LIGHT_GRAY);
	}

	/** The return from another screen or a new size of the window. */
	@Override
	protected void repositionElements() {
		double scroll = list.scrollAmount();
		rebuildWidgets();
		list.setScrollAmount(scroll);
	}

	@Override
	public void removed() {
		icons.releaseTextures();
	}

	@Override
	public void onClose() {
		minecraft.gui.setScreen(parent);
	}
}
