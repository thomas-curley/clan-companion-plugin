package com.clancompanion.plugin;

import java.time.Instant;
import java.util.Map;

/** Body for POST /api/plugin/events. */
class PluginEventRequest
{
	final String eventType;
	final String occurredAt;
	final Map<String, Object> detail;
	final String clientEventId;

	PluginEventRequest(String eventType, Map<String, Object> detail, String clientEventId)
	{
		this.eventType = eventType;
		this.occurredAt = Instant.now().toString();
		this.detail = detail;
		this.clientEventId = clientEventId;
	}
}
