package com.clancompanion.plugin;

/** Mirrors POST /api/plugin/admin/ingame-events/{id}/mark-added's response body. */
class MarkIngameAddedResponse extends ClanSiteApiClient.ApiResponse
{
	boolean marked;
}
