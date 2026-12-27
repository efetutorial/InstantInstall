package instantinstall.screen;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.client.gui.layouts.AbstractLayout;
import net.minecraft.client.gui.layouts.LayoutElement;

/** Pictures in lines, like words of a text. The missing ones take no place. */
final class PictureFlow extends AbstractLayout {

	private static final int GAP = 4;

	private final List<PictureButton> pictures;

	PictureFlow(List<PictureButton> pictures, int width) {
		super(0, 0, width, 0);
		this.pictures = new ArrayList<>(pictures);
	}

	@Override
	public void visitChildren(Consumer<LayoutElement> visitor) {
		pictures.forEach(visitor);
	}

	@Override
	public void removeChildren() {
		pictures.clear();
	}

	@Override
	public void arrangeElements() {
		int x = 0;
		int y = 0;
		int lineHeight = 0;
		for (PictureButton picture : pictures) {
			picture.fit();
			if (!picture.active) continue;
			if (x + picture.getWidth() > width) {
				x = 0;
				y += lineHeight + GAP;
				lineHeight = 0;
			}
			picture.setPosition(getX() + x, getY() + y);
			x += picture.getWidth() + GAP;
			lineHeight = Math.max(lineHeight, picture.getHeight());
		}
		height = y + lineHeight;
	}
}
