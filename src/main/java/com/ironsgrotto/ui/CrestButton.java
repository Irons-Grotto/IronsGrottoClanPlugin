package com.ironsgrotto.ui;

import com.ironsgrotto.progress.GameIds;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import net.runelite.api.widgets.JavaScriptCallback;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetType;
import net.runelite.client.game.SpriteOverride;

/**
 * The plugin's button on the game's own interfaces: a small stone square with
 * the clan crest. Drawn on the collection log and the equipment tab.
 */
public final class CrestButton
{
	/** Names every widget a button is made of, so ours can be told from other plugins'. */
	public static final String NAME = "Irons Grotto";
	private static final int CORNER = 9;
	private static final int ICON_SIZE = 16;
	/** Fully see-through: the click layer over the button draws nothing. */
	private static final int TRANSPARENT = 255;

	/** The crest, registered as a game sprite so a widget can draw it. */
	@Getter
	@RequiredArgsConstructor
	public enum Sprites implements SpriteOverride
	{
		CREST(-24_801, "/com/ironsgrotto/panel_icon.png");

		private final int spriteId;
		private final String fileName;
	}

	private CrestButton()
	{
	}

	/** Adds the button to {@code parent}. Client thread. */
	public static void add(Widget parent, int x, int y, int size, int xMode, int yMode, String action, Runnable onClick)
	{
		int edge = size - 2 * CORNER;
		int[] sprites = GameIds.BUTTON_SPRITES;

		Widget[] frame = {
			graphic(parent, sprites[0], x, y, size, size, xMode, yMode),
			graphic(parent, sprites[1], x, y, CORNER, CORNER, xMode, yMode),
			graphic(parent, sprites[2], x + size - CORNER, y, CORNER, CORNER, xMode, yMode),
			graphic(parent, sprites[3], x, y + size - CORNER, CORNER, CORNER, xMode, yMode),
			graphic(parent, sprites[4], x + size - CORNER, y + size - CORNER, CORNER, CORNER, xMode, yMode),
			graphic(parent, sprites[5], x, y + CORNER, CORNER, edge, xMode, yMode),
			graphic(parent, sprites[6], x + CORNER, y, edge, CORNER, xMode, yMode),
			graphic(parent, sprites[7], x + size - CORNER, y + CORNER, CORNER, edge, xMode, yMode),
			graphic(parent, sprites[8], x + CORNER, y + size - CORNER, edge, CORNER, xMode, yMode),
		};
		int inset = (size - ICON_SIZE) / 2;
		graphic(parent, Sprites.CREST.getSpriteId(), x + inset, y + inset, ICON_SIZE, ICON_SIZE, xMode, yMode);

		// On top of everything, so the whole button takes the mouse.
		Widget clickLayer = parent.createChild(-1, WidgetType.RECTANGLE)
			.setFilled(true)
			.setOpacity(TRANSPARENT)
			.setXPositionMode(xMode)
			.setYPositionMode(yMode)
			.setPos(x, y)
			.setSize(size, size)
			.setName(NAME);
		clickLayer.setHasListener(true);
		clickLayer.setOnMouseOverListener((JavaScriptCallback) ev -> hover(frame, true));
		clickLayer.setOnMouseLeaveListener((JavaScriptCallback) ev -> hover(frame, false));
		clickLayer.setAction(0, action);
		clickLayer.setOnOpListener((JavaScriptCallback) ev -> onClick.run());
		clickLayer.revalidate();
	}

	public static boolean isOn(Widget parent)
	{
		Widget[] children = parent.getChildren();
		if (children == null)
		{
			return false;
		}
		for (Widget child : children)
		{
			if (child != null && NAME.equals(child.getName()) && !child.isSelfHidden())
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Takes the button off. When it's the only custom widget there they're all
	 * cleared; otherwise only ours are hidden, never someone else's deleted.
	 */
	public static void remove(Widget parent)
	{
		Widget[] children = parent.getChildren();
		if (children == null || children.length == 0)
		{
			return;
		}

		boolean onlyOurs = true;
		for (Widget child : children)
		{
			if (child != null && !NAME.equals(child.getName()))
			{
				onlyOurs = false;
				break;
			}
		}

		if (onlyOurs)
		{
			parent.deleteAllChildren();
		}
		else
		{
			for (Widget child : children)
			{
				if (child != null && NAME.equals(child.getName()))
				{
					child.setHidden(true);
				}
			}
		}
		parent.revalidate();
	}

	private static Widget graphic(Widget parent, int sprite, int x, int y, int w, int h, int xMode, int yMode)
	{
		Widget widget = parent.createChild(-1, WidgetType.GRAPHIC)
			.setSpriteId(sprite)
			.setXPositionMode(xMode)
			.setYPositionMode(yMode)
			.setPos(x, y)
			.setSize(w, h)
			.setName(NAME);
		widget.revalidate();
		return widget;
	}

	private static void hover(Widget[] frame, boolean hovered)
	{
		int[] sprites = hovered ? GameIds.BUTTON_SPRITES_HOVERED : GameIds.BUTTON_SPRITES;
		for (int i = 0; i < frame.length; i++)
		{
			frame[i].setSpriteId(sprites[i]);
		}
	}
}
