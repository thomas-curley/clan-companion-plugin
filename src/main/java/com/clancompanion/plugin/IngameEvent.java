package com.clancompanion.plugin;

/** One row from GET /api/plugin/admin/ingame-events -- an upcoming event pre-translated into OSRS's in-game panel values. */
class IngameEvent
{
	String id;
	String title;
	Integer world;
	boolean addedIngame;
	String osrsType;
	String osrsSubtype;
	String osrsActivity;
	String osrsJoinRank;
	int osrsDurationDays;
	/** Formatted DD-Mon-YYYY, matching the site's own /admin/ingame-events display. */
	String dateStr;
	/** Formatted HH:MM (UTC). */
	String timeStr;
}
