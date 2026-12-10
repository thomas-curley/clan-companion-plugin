package com.clancompanion.plugin;

import java.util.List;

/** Mirrors GET /api/plugin/admin/ingame-events's response body. */
class IngameEventsResponse extends ClanSiteApiClient.ApiResponse
{
	List<IngameEvent> events;
}
