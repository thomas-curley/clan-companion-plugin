package com.clancompanion.plugin;

import net.runelite.api.gameval.InterfaceID;

/**
 * One field of OSRS's real in-game "Clan Home: Events" creation form, in the
 * order the guide walks through them. Widget IDs are RuneLite's own
 * generated constants (InterfaceID.ClansEventsCreate) for that exact
 * interface -- not guessed. TYPE/SUBTYPE/ACTIVITY are chosen from the
 * interface's shared dropdown popup via their own named option-list
 * constants (DROPDOWN_TYPE/DROPDOWN_SUBTYPE/DROPDOWN_ACTIVITY). Join Rank is
 * confirmed live to be a dropdown too, but has no dedicated named constant
 * of its own -- it falls back to the shared popup's generic DROPDOWN_BOX.
 * Date/Time/World/Duration are plain fields (confirmed live, not dropdowns)
 * -- the guide just highlights those and labels the target value.
 */
enum IngameEventGuideField
{
	TYPE("Type", InterfaceID.ClansEventsCreate.TYPE, InterfaceID.ClansEventsCreate.DROPDOWN_TYPE)
		{
			@Override
			String targetValue(IngameEvent event) { return event.osrsType; }
		},
	SUBTYPE("Subtype", InterfaceID.ClansEventsCreate.SUBTYPE, InterfaceID.ClansEventsCreate.DROPDOWN_SUBTYPE)
		{
			@Override
			String targetValue(IngameEvent event) { return event.osrsSubtype; }
		},
	ACTIVITY("Activity", InterfaceID.ClansEventsCreate.ACTIVITY, InterfaceID.ClansEventsCreate.DROPDOWN_ACTIVITY)
		{
			@Override
			String targetValue(IngameEvent event) { return event.osrsActivity; }
		},
	DATE("Date", InterfaceID.ClansEventsCreate.DATE, -1)
		{
			@Override
			String targetValue(IngameEvent event) { return event.dateStr; }
		},
	TIME("Time", InterfaceID.ClansEventsCreate.TIME, -1)
		{
			@Override
			String targetValue(IngameEvent event) { return event.timeStr; }
		},
	WORLD("World", InterfaceID.ClansEventsCreate.WORLD, -1)
		{
			@Override
			String targetValue(IngameEvent event) { return event.world != null ? String.valueOf(event.world) : null; }
		},
	DURATION("Duration", InterfaceID.ClansEventsCreate.DURATION, -1)
		{
			@Override
			String targetValue(IngameEvent event) { return event.osrsDurationDays + (event.osrsDurationDays == 1 ? " Day" : " Days"); }
		},
	RANK_TO_VIEW("Join Rank", InterfaceID.ClansEventsCreate.RANK_TO_VIEW, InterfaceID.ClansEventsCreate.DROPDOWN_BOX)
		{
			@Override
			String targetValue(IngameEvent event) { return event.osrsJoinRank; }
		};

	final String label;
	final int fieldWidgetId;
	/** Packed widget id of this field's option list inside the shared dropdown popup, or -1 if this field isn't known to use it. */
	final int dropdownOptionsWidgetId;

	IngameEventGuideField(String label, int fieldWidgetId, int dropdownOptionsWidgetId)
	{
		this.label = label;
		this.fieldWidgetId = fieldWidgetId;
		this.dropdownOptionsWidgetId = dropdownOptionsWidgetId;
	}

	boolean isDropdown()
	{
		return dropdownOptionsWidgetId != -1;
	}

	abstract String targetValue(IngameEvent event);
}
