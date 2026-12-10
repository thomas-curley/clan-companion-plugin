package com.clancompanion.plugin;

/** Mirrors DELETE /api/plugin/events/{id}/checkin's response body, success or error. */
class RemoveCheckInResponse extends ClanSiteApiClient.ApiResponse
{
	boolean removed;
}
