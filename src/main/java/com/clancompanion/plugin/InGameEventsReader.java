package com.clancompanion.plugin;

import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;

/**
 * Reads OSRS's live "Clan Home: Events" list panel (InterfaceID.ClansEvents)
 * to see which events already exist in-game -- only works while that panel
 * is actually open in the client, since a closed interface's widgets aren't
 * populated. Purely read-only: never simulates clicks or otherwise sends
 * input, same as every other RuneLite plugin -- automating game actions is
 * against both RuneLite's plugin rules and Jagex's rules.
 *
 * Best-effort: LIST_CONTENTS_DATE/TIME/WORLD are assumed to be "template"
 * widgets whose getDynamicChildren() yields one text widget per list row
 * (the common OSRS list-interface pattern), but this hasn't been confirmed
 * against a live client. If readOpenList() comes back empty while the panel
 * visibly has events in it, the debug log line below has the raw child
 * counts needed to fix the parsing.
 */
@Slf4j
class InGameEventsReader
{
	private final Client client;

	@Inject
	InGameEventsReader(Client client)
	{
		this.client = client;
	}

	static class InGameEventRow
	{
		String dateStr;
		String timeStr;
		String world;
	}

	/** Null if the Clan Home Events list isn't currently open (nothing to read); empty if it's open but has no events. */
	List<InGameEventRow> readOpenList()
	{
		Widget dateColumn = client.getWidget(InterfaceID.ClansEvents.LIST_CONTENTS_DATE);
		if (dateColumn == null)
		{
			return null;
		}

		Widget timeColumn = client.getWidget(InterfaceID.ClansEvents.LIST_CONTENTS_TIME);
		Widget worldColumn = client.getWidget(InterfaceID.ClansEvents.LIST_CONTENTS_WORLD);

		Widget[] dateRows = dateColumn.getDynamicChildren();
		Widget[] timeRows = timeColumn != null ? timeColumn.getDynamicChildren() : null;
		Widget[] worldRows = worldColumn != null ? worldColumn.getDynamicChildren() : null;

		List<InGameEventRow> rows = new ArrayList<>();
		if (dateRows == null)
		{
			log.debug("Clan Home Events list is open but LIST_CONTENTS_DATE has no dynamic children");
			return rows;
		}

		for (int i = 0; i < dateRows.length; i++)
		{
			InGameEventRow row = new InGameEventRow();
			row.dateStr = dateRows[i] != null ? dateRows[i].getText() : null;
			row.timeStr = timeRows != null && i < timeRows.length && timeRows[i] != null ? timeRows[i].getText() : null;
			row.world = worldRows != null && i < worldRows.length && worldRows[i] != null ? worldRows[i].getText() : null;
			rows.add(row);
		}

		log.debug("Read {} in-game event row(s) from the Clan Home Events list", rows.size());
		return rows;
	}

	/**
	 * Substring compare rather than exact -- confirmed live that these
	 * columns come back label-prefixed and/or combined with neighboring
	 * fields (e.g. time renders as "00:00 UTC", and duration/world/rank
	 * share one line as "Days: 1  World: 404  Rank: Guest"), not the bare
	 * value alone.
	 */
	private static boolean similar(String columnText, String target)
	{
		if (columnText == null || target == null || target.trim().isEmpty())
		{
			return false;
		}
		return columnText.trim().toLowerCase().contains(target.trim().toLowerCase());
	}

	/** True if this translated site event already has a matching row in the currently-open in-game list. */
	static boolean isPresentIn(IngameEvent event, List<InGameEventRow> rows)
	{
		if (rows == null || event.world == null)
		{
			return false;
		}
		String worldStr = String.valueOf(event.world);
		for (InGameEventRow row : rows)
		{
			if (similar(row.dateStr, event.dateStr) && similar(row.timeStr, event.timeStr) && similar(row.world, worldStr))
			{
				return true;
			}
		}
		return false;
	}
}
