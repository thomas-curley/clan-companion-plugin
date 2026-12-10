package com.clancompanion.plugin;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.Point;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.OverlayUtil;

/**
 * Draws the highlight for the in-game event creation guide directly onto
 * the game view -- a box around the current field (and, for dropdown
 * fields, the matching option once its popup is open), plus a label naming
 * the target value. Read-only: this only draws, it never clicks or types
 * anything -- ClanCompanionPlugin's GameTick handler is what notices a field's
 * text now matches and advances the guide.
 */
class IngameEventGuideOverlay extends Overlay
{
	private static final Color LABEL_COLOR = Color.WHITE;

	private final Client client;

	private IngameEventGuide guide;
	// Highlight colour follows the clan's chosen theme (see Theme.java);
	// kept as a field with the old constant's name so the drawing code
	// below reads the same.
	private Color HIGHLIGHT_COLOR = Theme.MOSS.highlight;

	void setTheme(Theme theme)
	{
		HIGHLIGHT_COLOR = theme.highlight;
	}

	@Inject
	IngameEventGuideOverlay(Client client)
	{
		this.client = client;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_WIDGETS);
	}

	void setGuide(IngameEventGuide guide)
	{
		this.guide = guide;
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		if (guide == null)
		{
			return null;
		}

		switch (guide.phase)
		{
			case OPEN_PANEL:
				// Nothing to point a box at -- the sidebar tab icons (Clan,
				// Inventory, etc.) sit in generic numbered slots whose
				// position is different per player, not a fixed widget.
				// Front-and-center banner instead, so it's not easy to miss
				// tucked away in the side panel's small status text.
				renderCenterBanner(graphics, "Open the Clan tab", "then Settings → Events");
				return null;
			case EDIT_MODE:
				highlightWidget(graphics, InterfaceID.ClansEvents.EDIT, "Click Edit Mode");
				return null;
			case CLICK_CREATE:
				highlightWidget(graphics, InterfaceID.ClansEvents.CREATE, "Click Create");
				return null;
			case FINAL_CREATE:
				highlightWidget(graphics, InterfaceID.ClansEventsCreate.CREATE, "Click Create to finish");
				return null;
			case FIELDS:
				renderFieldStep(graphics);
				return null;
			default:
				return null;
		}
	}

	/** A short two-line banner centered over the game view, for a step with no widget to point at. */
	private void renderCenterBanner(Graphics2D graphics, String line1, String line2)
	{
		int canvasWidth = client.getCanvasWidth();
		int canvasHeight = client.getCanvasHeight();
		if (canvasWidth <= 0 || canvasHeight <= 0)
		{
			return;
		}

		Font font = FontManager.getRunescapeBoldFont();
		graphics.setFont(font);
		FontMetrics fm = graphics.getFontMetrics();

		int textWidth = Math.max(fm.stringWidth(line1), fm.stringWidth(line2));
		int paddingX = 24;
		int paddingY = 14;
		int lineHeight = fm.getHeight();
		int boxWidth = textWidth + paddingX * 2;
		int boxHeight = lineHeight * 2 + paddingY * 2;

		int x = (canvasWidth - boxWidth) / 2;
		int y = (canvasHeight - boxHeight) / 2;

		graphics.setColor(new Color(0, 0, 0, 190));
		graphics.fillRoundRect(x, y, boxWidth, boxHeight, 14, 14);
		graphics.setStroke(new BasicStroke(2));
		graphics.setColor(HIGHLIGHT_COLOR);
		graphics.drawRoundRect(x, y, boxWidth, boxHeight, 14, 14);

		graphics.setColor(Color.WHITE);
		graphics.drawString(line1, x + (boxWidth - fm.stringWidth(line1)) / 2, y + paddingY + fm.getAscent());
		graphics.setColor(HIGHLIGHT_COLOR);
		graphics.drawString(line2, x + (boxWidth - fm.stringWidth(line2)) / 2, y + paddingY + lineHeight + fm.getAscent());
	}

	private void renderFieldStep(Graphics2D graphics)
	{
		IngameEventGuideField field = guide.currentField();
		if (field == null)
		{
			return;
		}

		String target = field.targetValue(guide.event);
		String label = field.label + ": " + (target != null && !target.trim().isEmpty() ? target : "(not set on the site)");
		highlightWidget(graphics, field.fieldWidgetId, label);

		if (field.isDropdown())
		{
			Widget option = findMatchingDropdownOption(field, target);
			if (option != null)
			{
				drawBox(graphics, option.getBounds(), "Select this");
			}
		}
	}

	private void highlightWidget(Graphics2D graphics, int widgetId, String label)
	{
		Widget widget = client.getWidget(widgetId);
		if (widget == null || widget.isHidden())
		{
			return;
		}
		drawBox(graphics, widget.getBounds(), label);
	}

	private void drawBox(Graphics2D graphics, Rectangle bounds, String label)
	{
		if (bounds == null || bounds.width <= 0 || bounds.height <= 0)
		{
			return;
		}
		graphics.setStroke(new BasicStroke(2));
		graphics.setColor(HIGHLIGHT_COLOR);
		graphics.draw(bounds);

		if (label != null)
		{
			OverlayUtil.renderTextLocation(graphics, new Point(bounds.x, Math.max(0, bounds.y - 6)), label, LABEL_COLOR);
		}
	}

	/**
	 * Scans the shared dropdown popup's option list for the entry whose text
	 * matches the target value. Only meaningful once the popup for this
	 * field is actually open -- returns null otherwise (or if no option
	 * matches, e.g. the site's value doesn't correspond to a real in-game
	 * option).
	 */
	private Widget findMatchingDropdownOption(IngameEventGuideField field, String target)
	{
		if (target == null || target.trim().isEmpty())
		{
			return null;
		}
		Widget optionsWidget = client.getWidget(field.dropdownOptionsWidgetId);
		if (optionsWidget == null)
		{
			return null;
		}
		Widget[] options = optionsWidget.getDynamicChildren();
		if (options == null)
		{
			return null;
		}
		for (Widget option : options)
		{
			if (option != null && option.getText() != null && option.getText().trim().equalsIgnoreCase(target.trim()))
			{
				return option;
			}
		}
		return null;
	}
}
