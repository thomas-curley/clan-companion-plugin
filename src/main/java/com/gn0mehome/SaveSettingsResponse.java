package com.gn0mehome;

/** Mirrors POST /api/plugin/admin/settings's response body. */
class SaveSettingsResponse extends ClanSiteApiClient.ApiResponse
{
	boolean saved;
	RemindersResponse.Branding branding;
}
