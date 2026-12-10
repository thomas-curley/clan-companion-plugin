package com.gn0mehome;

/** Mirrors DELETE /api/plugin/events/{id}/checkin's response body, success or error. */
class RemoveCheckInResponse extends ClanSiteApiClient.ApiResponse
{
	boolean removed;
}
