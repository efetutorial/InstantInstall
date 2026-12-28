package instantinstall.screen;

import java.text.NumberFormat;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.google.common.collect.Lists;
import instantinstall.modrinth.Project;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;

final class ProjectList extends ContainerObjectSelectionList<ProjectList.Row> {

	private static final int MAX_ROW_WIDTH = 360;
	private static final int CARDS_MARGIN = 8; // the scrollbar fits into it
	private static final int MIN_CARD_WIDTH = 150;
	private static final int SIDE_SPACE = 20; // for the scrollbar in a narrow window
	private static final int GAP = 4;

	private final Pictures pictures;

	ProjectList(Minecraft minecraft, int width, int height, int y, Pictures pictures) {
		super(minecraft, width, height, y, Card.HEIGHT + 2 * Row.CONTENT_PADDING);
		this.pictures = pictures;
	}

	/** @param areInstalled - whether the player looks at own mods and may want to turn them off */
	void show(List<Project> projects, boolean areInstalled) {
		clearEntries();
		showMore(projects, areInstalled);
		setScrollAmount(0);
	}

	/** @param projects - those that are shown already and new ones after them */
	void showMore(List<Project> projects, boolean areInstalled) {
		int columns = columns();
		if (!children().isEmpty() && children().getLast().cards.size() < columns) removeEntry(children().getLast()); // it has a place for new ones
		List<Project> added = projects.subList(children().size() * columns, projects.size());
		for (List<Project> row : Lists.partition(added, columns)) addEntry(new Row(row, areInstalled));
	}

	/** Whether less than one more screen is left below. */
	boolean isNearEnd() {
		return getScrollAmount() >= getMaxScroll() - height;
	}

	/** Of a page in the middle of the screen. */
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
		return width - 2 * CARDS_MARGIN;
	}

	@Override
	protected int getScrollbarPosition() {
		return getRight() - SCROLLBAR_WIDTH;
	}

	private int columns() {
		return Math.max(1, (getRowWidth() + GAP) / (MIN_CARD_WIDTH + GAP));
	}

	/** Cards next to each other with their buttons. */
	final class Row extends ContainerObjectSelectionList.Entry<Row> {

		static final int CONTENT_PADDING = 2; // free space of a list around a row

		private final List<Card> cards;
		private final List<ActionButton> actions;
		private final List<AbstractWidget> widgets = new ArrayList<>();

		Row(List<Project> projects, boolean areInstalled) {
			int width = (getRowWidth() - 2 * CONTENT_PADDING + GAP) / columns() - GAP;
			cards = projects.stream().map(project -> new Card(project, width, pictures)).toList();
			actions = projects.stream().map(project -> new ActionButton(project, areInstalled)).toList();
			widgets.addAll(actions); // the first one below the mouse is clicked
			widgets.addAll(cards);
		}

		@Override
		public void render(GuiGraphics graphics, int index, int y, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
			int x = left;
			for (int i = 0; i < cards.size(); i++) {
				Card card = cards.get(i);
				ActionButton action = actions.get(i);
				card.setPosition(x, y);
				card.render(graphics, mouseX, mouseY, partialTick);
				action.setPosition(card.getRight() - Card.PADDING - action.getWidth(), card.getBottom() - Card.PADDING - action.getHeight());
				action.render(graphics, mouseX, mouseY, partialTick);
				x += card.getWidth() + GAP;
			}
		}

		@Override
		public List<? extends GuiEventListener> children() {
			return widgets;
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return widgets;
		}
	}
}
