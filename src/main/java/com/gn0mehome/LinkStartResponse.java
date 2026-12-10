package com.gn0mehome;

/** Mirrors POST /api/plugin/link/start's response body. */
class LinkStartResponse extends ClanSiteApiClient.ApiResponse
{
	String code;
	String expiresAt;
	String linkUrl;
}
