package com.clancompanion.plugin;

/** Mirrors POST /api/plugin/admin/payouts/{id}/mark-paid's response body. */
class MarkPaidResponse extends ClanSiteApiClient.ApiResponse
{
	boolean paid;
	/** True when the site refused because a payment screenshot is required. */
	boolean needsScreenshot;
	boolean screenshotUploaded;
}
