package com.clancompanion.plugin;

import java.awt.Color;
import net.runelite.client.ui.ColorScheme;

/**
 * Colour theme sets the panel and overlay render with. Chosen once by the
 * clan owner (from inside the plugin) and stored on the clan's site, so
 * every member's plugin picks up the same one -- RuneLite config is
 * per-user, so this can't live in the plugin's own settings. Keys must
 * match the site's PLUGIN_THEMES list. MOSS is the original palette and
 * the default.
 */
enum Theme
{
	MOSS("moss", "Moss (green & gold)",
		new Color(0x4a, 0x7a, 0x52), new Color(0x3d, 0x66, 0x44), new Color(0xa9, 0xd1, 0xac),
		new Color(0xe4, 0xc5, 0x83), new Color(0xd9, 0x9b, 0x81), new Color(0x4a, 0xd1, 0x6a)),
	EMBER("ember", "Ember (red & amber)",
		new Color(0x8a, 0x3a, 0x2e), new Color(0x6e, 0x2c, 0x22), new Color(0xf2, 0xb8, 0x9a),
		new Color(0xf0, 0xc0, 0x6a), new Color(0xe8, 0x8c, 0x5a), new Color(0xf2, 0x8c, 0x4a)),
	TIDE("tide", "Tide (blue & silver)",
		new Color(0x2f, 0x5d, 0x86), new Color(0x24, 0x4a, 0x6c), new Color(0xa6, 0xcc, 0xf0),
		new Color(0xcf, 0xd8, 0xe3), new Color(0x8f, 0xb8, 0xd9), new Color(0x5a, 0xb4, 0xf5)),
	SLATE("slate", "Slate (grey & gold)",
		new Color(0x4c, 0x52, 0x5a), new Color(0x3a, 0x3f, 0x46), new Color(0xd0, 0xd4, 0xd9),
		new Color(0xe4, 0xc5, 0x83), new Color(0xb8, 0xbe, 0xc6), new Color(0xe4, 0xc5, 0x83));

	final String key;
	final String label;
	/** Header card gradient start/end and its title text colour. */
	final Color headerStart;
	final Color headerEnd;
	final Color headerAccent;
	/** Prize / points highlight (was "gold"). */
	final Color prize;
	/** Non-zero backlog counts (was "rust"). */
	final Color backlogNonZero;
	/** In-game guide highlight box. */
	final Color highlight;

	Theme(String key, String label, Color headerStart, Color headerEnd, Color headerAccent, Color prize, Color backlogNonZero, Color highlight)
	{
		this.key = key;
		this.label = label;
		this.headerStart = headerStart;
		this.headerEnd = headerEnd;
		this.headerAccent = headerAccent;
		this.prize = prize;
		this.backlogNonZero = backlogNonZero;
		this.highlight = highlight;
	}

	/** Shared across themes -- card surface and "nothing here" grey. */
	static final Color CARD_BACKGROUND = new Color(0x31, 0x31, 0x31);
	static final Color MUTED = new Color(0x6b, 0x6b, 0x6b);
	static final Color BACKLOG_ZERO = ColorScheme.MEDIUM_GRAY_COLOR;

	/** Checked-in dot -- uses the header accent so it stays on-theme. */
	Color signedUp()
	{
		return headerAccent;
	}

	static Theme fromKey(String key)
	{
		for (Theme theme : values())
		{
			if (theme.key.equalsIgnoreCase(key))
			{
				return theme;
			}
		}
		return MOSS;
	}
}
