package com.clancompanion.plugin;

/** Mirrors POST /api/plugin/events/{id}/checkin's response body, success or error. */
class CheckInResponse extends ClanSiteApiClient.ApiResponse
{
	boolean checkedIn;
	String name;
	// True on a failure specifically caused by a missing/wrong code -- lets
	// the caller prompt and retry even if its own cached view of the event
	// (from the last poll) thought no code was needed.
	boolean codeRequired;
}
