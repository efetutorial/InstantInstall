package instantinstall.screen;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import instantinstall.install.Installer;
import instantinstall.install.Installer.State;
import instantinstall.modrinth.Category;
import instantinstall.modrinth.Kind;
import instantinstall.modrinth.Modrinth;
import instantinstall.modrinth.Project;
import instantinstall.modrinth.Sorting;
import modinjector.game.Game;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;

/** Search on Modrinth with a list of the found mods or packs. */
public final class InstallerScreen extends Screen {

	private static final int HEADER_HEIGHT = 48;
	private static final int HEADER_SPACING = 4;
	private static final int BUTTON_WIDTH = 60; // five of them fit into the narrowest window, 320
	private static final int UPDATE_WIDTH = 90;
	private static final int MENU_WIDTH = 96;
	private static final int SEARCH_DELAY_TICKS = 6; // 0.3 s, so that not every letter is a request
	private static final int RETRY_DELAY = 5; // seconds after a page that could not be loaded

	private final Screen parent;
	private String query = "";
	private Kind kind = Kind.MOD;
	private Category category = Category.ALL;
	private Sorting sorting = Sorting.DOWNLOADS;
	private boolean showsInstalled;
	private CompletableFuture<List<Project>> installed;
	private List<Project> projects = List.of();
	private Component status = Component.empty();
	private int ticksToSearch = 1;
	private int searches;
	/** Number of the results that Modrinth has sent for this search. */
	private int offset;
	/** Whether the next page can be loaded now. */
	private boolean hasMore;
	private final Pictures icons = new Pictures(() -> {});
	private ProjectList list;
	private Button updateAll;

	public InstallerScreen(Screen parent) {
		super(Component.translatable("instant-install.title"));
		this.parent = parent;
		Installer.refresh();
	}

	@Override
	protected void init() {
		HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this, HEADER_HEIGHT, 0);
		LinearLayout header = layout.addToHeader(LinearLayout.vertical().spacing(HEADER_SPACING));
		header.defaultCellSetting().alignHorizontallyCenter();
		LinearLayout views = header.addChild(LinearLayout.horizontal().spacing(HEADER_SPACING));
		views.addChild(viewButton("browse", false));
		views.addChild(viewButton("installed", true));
		views.addChild(button(Component.translatable("instant-install.profiles"), () -> minecraft.gui.setScreen(new ProfilesScreen(this))));
		views.addChild(button(Component.translatable("instant-install.settings"), () -> minecraft.gui.setScreen(new SettingsScreen(this))));
		views.addChild(button(CommonComponents.GUI_DONE, this::onClose));
		LinearLayout filters = header.addChild(LinearLayout.horizontal().spacing(HEADER_SPACING));
		int menuWidth = showsInstalled ? UPDATE_WIDTH : MENU_WIDTH;
		filters.addChild(Menu.button(this, MENU_WIDTH, Kind.values(), kind, Kind::label, value -> {
			kind = value;
			category = Category.ALL;
			installed = null;
			rebuildWidgets();
			search();
		}));
		int searchWidth = ProjectList.rowWidth(width) - MENU_WIDTH - menuWidth - 2 * HEADER_SPACING;
		Component hint = Component.translatable("instant-install.search");
		EditBox search = filters.addChild(new EditBox(font, searchWidth, Button.DEFAULT_HEIGHT, hint));
		search.setHint(hint.copy().withColor(CommonColors.GRAY));
		search.setValue(query);
		search.setResponder(this::searchLater);
		updateAll = Button.builder(Component.translatable("instant-install.update_all"), button -> Installer.updateAll(projects)).width(UPDATE_WIDTH).build();
		if (showsInstalled) {
			filters.addChild(updateAll);
		} else {
			filters.addChild(Menu.button(this, MENU_WIDTH, Sorting.values(), sorting, Sorting::label, value -> {
				sorting = value;
				rebuildWidgets();
				search();
			}));
		}
		LinearLayout content = layout.addToContents(LinearLayout.horizontal());
		if (!showsInstalled) content.addChild(categories(layout.getContentHeight()));
		int listWidth = showsInstalled ? width : width - CategoryButton.WIDTH;
		list = content.addChild(new ProjectList(minecraft, listWidth, layout.getContentHeight(), layout.getHeaderHeight(), icons));
		list.show(projects, showsInstalled);
		layout.arrangeElements();
		list.updateSizeAndPosition(listWidth, list.getHeight(), list.getX(), list.getY()); // moves its rows too
		layout.visitWidgets(this::addRenderableWidget);
		setInitialFocus(search);
	}

	private LinearLayout categories(int height) {
		LinearLayout categories = LinearLayout.vertical();
		int buttonHeight = Math.min(Button.DEFAULT_HEIGHT, height / kind.categories().size());
		for (Category value : kind.categories()) {
			categories.addChild(new CategoryButton(value, buttonHeight, button -> {
				category = value;
				rebuildWidgets();
				search();
			})).active = value != category;
		}
		return categories;
	}

	private static Button button(Component name, Runnable action) {
		return Button.builder(name, button -> action.run()).width(BUTTON_WIDTH).build();
	}

	private Button viewButton(String name, boolean isInstalled) {
		Button view = button(Component.translatable("instant-install.view." + name), () -> {
			showsInstalled = isInstalled;
			installed = null; // look again
			rebuildWidgets();
			search();
		});
		view.active = showsInstalled != isInstalled;
		return view;
	}

	private void searchLater(String text) {
		if (text.equals(query)) return;
		query = text;
		ticksToSearch = SEARCH_DELAY_TICKS;
	}

	@Override
	public void tick() {
		updateAll.active = showsInstalled && projects.stream().anyMatch(project -> Installer.state(project) == State.OUTDATED);
		if (ticksToSearch > 0 && --ticksToSearch == 0) search();
		if (hasMore && ticksToSearch == 0 && list.isNearEnd()) loadMore();
	}

	private void search() {
		int number = ++searches;
		show(List.of(), Component.translatable("instant-install.searching"));
		(showsInstalled ? findInstalled() : Modrinth.search(query, kind, category, sorting, 0)).whenCompleteAsync((found, error) -> {
			if (number != searches) return; // the text has changed since then
			if (error != null) show(List.of(), Problems.describe(error));
			else show(found, Component.translatable("instant-install.nothing_found"));
			hasMore = !showsInstalled && !projects.isEmpty();
		}, Game::execute);
	}

	private void loadMore() {
		int number = searches;
		hasMore = false; // until this page is here
		Modrinth.search(query, kind, category, sorting, offset).whenCompleteAsync((found, error) -> {
			if (number != searches) return;
			if (error != null) {
				CompletableFuture.delayedExecutor(RETRY_DELAY, TimeUnit.SECONDS, Game::execute).execute(() -> hasMore |= number == searches);
				return;
			}
			offset += found.size();
			hasMore = !found.isEmpty();
			Set<String> shown = projects.stream().map(Project::key).collect(Collectors.toSet()); // the order can change between two pages
			projects = Stream.concat(projects.stream(), found.stream().filter(project -> !shown.contains(project.key()))).toList();
			list.showMore(projects, showsInstalled);
		}, Game::execute);
	}

	private CompletableFuture<List<Project>> findInstalled() {
		String text = query.toLowerCase(Locale.ROOT);
		if (installed == null) installed = Installer.installed(kind);
		return installed.thenApply(mods -> mods.stream()
				.filter(mod -> mod.title().toLowerCase(Locale.ROOT).contains(text))
				.sorted(Comparator.comparing(Project::title, String.CASE_INSENSITIVE_ORDER)).toList());
	}

	@Override
	public void onFilesDrop(List<Path> files) {
		Installer.drop(files, mods -> {
			searches++; // a running search must not replace them
			show(mods, Component.translatable("instant-install.nothing_found"));
		});
	}

	private void show(List<Project> found, Component statusWhenEmpty) {
		projects = found;
		offset = found.size();
		hasMore = false;
		status = statusWhenEmpty;
		list.show(found, showsInstalled);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		if (projects.isEmpty()) graphics.centeredText(font, status, list.getX() + list.getWidth() / 2, list.getY() + list.getHeight() / 2, CommonColors.LIGHT_GRAY);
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
