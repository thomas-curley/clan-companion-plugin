package com.clancompanion.plugin;

/** Mirrors GET /api/plugin/link/poll's response body. status is one of pending | approved | consumed | expired | invalid. */
class LinkPollResponse extends ClanSiteApiClient.ApiResponse
{
	String status;
	/** Only present when status == "approved" -- the one and only time the plaintext key is sent. */
	String token;
}
