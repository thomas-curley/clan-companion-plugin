package com.clancompanion.plugin;

import java.util.List;

/** Mirrors GET /api/plugin/admin/payouts's response body. */
class AdminPayoutsResponse extends ClanSiteApiClient.ApiResponse
{
	List<AdminPayout> payouts;
}
