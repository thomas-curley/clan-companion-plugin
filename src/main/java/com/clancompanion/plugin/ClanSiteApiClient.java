package com.clancompanion.plugin;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Every call to the clan website's /api/plugin/* routes. The website is
 * whatever the member enters as "Clan website URL". Uses RuneLite's injected
 * OkHttpClient and Gson (never new instances), and every request is
 * sent with enqueue() so nothing ever blocks the client thread or RuneLite's
 * shared executor. Callbacks run on OkHttp's dispatcher thread: callers must
 * hop to the EDT (SwingUtilities.invokeLater) before touching Swing, and to
 * the client thread before touching game state.
 *
 * The linked-client token is only ever placed in the Authorization header,
 * and only sent to the site that issued it (see tokenFor). It is never logged.
 */
@Slf4j
@Singleton
public class ClanSiteApiClient
{
	/** Result.status when no valid Clan website URL is set. */
	static final int NOT_CONFIGURED = -1;

	private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

	private final OkHttpClient httpClient;
	private final Gson gson;
	private final ClanCompanionConfig config;

	@Inject
	public ClanSiteApiClient(OkHttpClient httpClient, Gson gson, ClanCompanionConfig config)
	{
		// Derived from the injected client (shares its connection pool and
		// settings), only with redirects off: a redirect to another host would
		// silently drop the Authorization header and read as a revoked link,
		// and OkHttp won't follow a 307 for a POST anyway. A redirect is
		// reported instead, with the address the member should enter.
		this.httpClient = httpClient.newBuilder()
			.followRedirects(false)
			.followSslRedirects(false)
			.build();
		this.gson = gson;
		this.config = config;
	}

	/** Base class for every response body: the site puts a human-readable message in "error" on failure. */
	static class ApiResponse
	{
		String error;
	}

	/**
	 * The outcome of one call. status is 0 when the site couldn't be reached
	 * at all; body is null when the site's answer wasn't the JSON we expect.
	 */
	static final class Result<T extends ApiResponse>
	{
		final int status;
		@Nullable
		final T body;
		/** Where the site tried to redirect to, if it answered with a redirect. */
		@Nullable
		final HttpUrl redirect;

		Result(int status, @Nullable T body)
		{
			this(status, body, null);
		}

		Result(int status, @Nullable T body, @Nullable HttpUrl redirect)
		{
			this.status = status;
			this.body = body;
			this.redirect = redirect;
		}

		boolean reachable()
		{
			return status > 0;
		}

		boolean ok()
		{
			return status >= 200 && status < 300 && body != null;
		}

		/** The site's own message if it sent one, else a short description of what went wrong. */
		String errorMessage()
		{
			if (body != null && body.error != null && !body.error.trim().isEmpty())
			{
				return body.error.trim();
			}
			if (status == NOT_CONFIGURED)
			{
				return "set your Clan website URL in the plugin settings";
			}
			if (!reachable())
			{
				return "couldn't reach the site";
			}
			if (redirect != null)
			{
				return "the site redirects to " + redirect.host() + " -- set the Clan website URL to "
					+ origin(redirect) + " in the plugin settings";
			}
			if (status == 429)
			{
				return "too many requests -- try again in a minute";
			}
			return "unexpected response from the site (status " + status + ")";
		}
	}

	/**
	 * The clan website as the member typed it, reduced to its origin
	 * ("https://host[:port]"). A missing scheme means https. Plain http is
	 * only accepted for localhost, for site development. Null if empty or
	 * not a usable address.
	 */
	@Nullable
	static HttpUrl parseSiteUrl(@Nullable String raw)
	{
		if (raw == null || raw.trim().isEmpty())
		{
			return null;
		}
		String text = raw.trim();
		if (text.matches("(?i)^[a-z][a-z0-9+.-]*://.*"))
		{
			if (!text.matches("(?i)^https?://.*"))
			{
				return null;
			}
		}
		else
		{
			text = "https://" + text;
		}
		HttpUrl url = HttpUrl.parse(text);
		if (url == null)
		{
			return null;
		}
		boolean local = url.host().equals("localhost") || url.host().equals("127.0.0.1");
		if (!url.isHttps() && !local)
		{
			return null;
		}
		return new HttpUrl.Builder().scheme(url.scheme()).host(url.host()).port(url.port()).build();
	}

	/** "https://host" (with the port only when it isn't the default). */
	static String origin(HttpUrl url)
	{
		HttpUrl bare = new HttpUrl.Builder().scheme(url.scheme()).host(url.host()).port(url.port()).build();
		return bare.toString().replaceAll("/$", "");
	}

	@Nullable
	HttpUrl site()
	{
		return parseSiteUrl(config.siteUrl());
	}

	/**
	 * True when this client holds a token issued by the currently configured
	 * site. Changing the Clan website URL makes the old token unusable here,
	 * so it can never be sent to a different server.
	 */
	boolean isLinked()
	{
		return tokenFor(site()) != null;
	}

	@Nullable
	private String tokenFor(@Nullable HttpUrl site)
	{
		String token = config.apiKey();
		if (site == null || token == null || token.trim().isEmpty())
		{
			return null;
		}
		return origin(site).equals(config.linkedSite()) ? token.trim() : null;
	}

	/** The endpoint on the configured site, or null if none is set. */
	@Nullable
	private HttpUrl.Builder url(String... pathSegments)
	{
		HttpUrl site = site();
		if (site == null)
		{
			return null;
		}
		HttpUrl.Builder b = site.newBuilder();
		for (String segment : pathSegments)
		{
			b.addPathSegment(segment);
		}
		return b;
	}

	/** An authenticated request to the configured site, or null if unconfigured or not linked to it. */
	@Nullable
	private Request.Builder authed(String... pathSegments)
	{
		HttpUrl.Builder url = url(pathSegments);
		String token = tokenFor(site());
		if (url == null || token == null)
		{
			return null;
		}
		return new Request.Builder().url(url.build()).header("Authorization", "Bearer " + token);
	}

	private static Map<String, String> singleton(String key, String value)
	{
		Map<String, String> map = new HashMap<>();
		map.put(key, value);
		return map;
	}

	private RequestBody json(Object payload)
	{
		return RequestBody.create(JSON, gson.toJson(payload));
	}

	/**
	 * Sends the request asynchronously and always calls back exactly once.
	 * The body is parsed whatever the HTTP status, because the site's error
	 * responses carry a useful message (a wrong check-in code, a missing
	 * permission) the member should see. A null request means there's no
	 * usable site (or no token for it): the callback gets NOT_CONFIGURED.
	 */
	private <T extends ApiResponse> void send(@Nullable Request.Builder builder, Class<T> type, Consumer<Result<T>> callback)
	{
		if (builder == null)
		{
			deliver(callback, new Result<>(NOT_CONFIGURED, null));
			return;
		}
		Request request = builder.build();
		httpClient.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("Clan site request to {} failed", request.url().encodedPath(), e);
				deliver(callback, new Result<>(0, null));
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				T body = null;
				HttpUrl redirect = null;
				try (ResponseBody responseBody = response.body())
				{
					if (response.isRedirect())
					{
						String location = response.header("Location");
						redirect = location != null ? request.url().resolve(location) : null;
					}
					else if (responseBody != null)
					{
						body = gson.fromJson(responseBody.charStream(), type);
					}
				}
				catch (JsonParseException e)
				{
					log.debug("Clan site response from {} wasn't the expected JSON (status {})",
						request.url().encodedPath(), response.code());
				}
				if (!response.isSuccessful())
				{
					log.debug("Clan site request to {} returned status {}", request.url().encodedPath(), response.code());
				}
				deliver(callback, new Result<>(response.code(), body, redirect));
			}
		});
	}

	private static <T extends ApiResponse> void deliver(Consumer<Result<T>> callback, Result<T> result)
	{
		try
		{
			callback.accept(result);
		}
		catch (RuntimeException e)
		{
			log.warn("Error handling a clan site response", e);
		}
	}

	private static HttpUrl.Builder on(HttpUrl site, String... pathSegments)
	{
		HttpUrl.Builder b = site.newBuilder();
		for (String segment : pathSegments)
		{
			b.addPathSegment(segment);
		}
		return b;
	}

	// ---------------------------------------------------------------------
	// Linking (no token yet). Both steps take the site explicitly, so the
	// poll always goes to the site that issued the code.
	// ---------------------------------------------------------------------

	/** Linking step 1: POST /api/plugin/link/start {clientSecret} -> 201 {code, expiresAt, linkUrl}. */
	void startLink(@Nullable HttpUrl site, String clientSecret, Consumer<Result<LinkStartResponse>> callback)
	{
		send(site == null ? null : new Request.Builder()
				.url(on(site, "api", "plugin", "link", "start").build())
				.post(json(singleton("clientSecret", clientSecret))),
			LinkStartResponse.class, callback);
	}

	/**
	 * Linking step 3: GET /api/plugin/link/poll?code=... with X-Client-Secret.
	 * Returns {status: pending|approved|consumed|expired|invalid}; the first
	 * approved poll also carries the token, exactly once.
	 */
	void pollLink(HttpUrl site, String code, String clientSecret, Consumer<Result<LinkPollResponse>> callback)
	{
		send(new Request.Builder()
				.url(on(site, "api", "plugin", "link", "poll").addQueryParameter("code", code).build())
				.header("X-Client-Secret", clientSecret),
			LinkPollResponse.class, callback);
	}

	// ---------------------------------------------------------------------
	// Member endpoints (Bearer token)
	// ---------------------------------------------------------------------

	/** GET /api/plugin/reminders: the digest the panel is built from. A 401 means the token is dead. */
	void fetchReminders(Consumer<Result<RemindersResponse>> callback)
	{
		send(authed("api", "plugin", "reminders"), RemindersResponse.class, callback);
	}

	/** POST /api/plugin/events {eventType, detail, clientEventId}. Fire and forget. */
	void postEvent(String eventType, Map<String, Object> detail, @Nullable String clientEventId)
	{
		Request.Builder request = authed("api", "plugin", "events");
		if (request != null)
		{
			request.post(json(new PluginEventRequest(eventType, detail, clientEventId)));
		}
		send(request, ApiResponse.class, r ->
		{
			if (!r.ok())
			{
				log.debug("Reporting {} to the clan site failed: {}", eventType, r.errorMessage());
			}
		});
	}

	/** POST /api/plugin/sync {accountType, combatLevel, totalLevel, totalXp}. Fire and forget. */
	void postSync(PlayerSyncRequest payload)
	{
		Request.Builder request = authed("api", "plugin", "sync");
		if (request != null)
		{
			request.post(json(payload));
		}
		send(request, ApiResponse.class, r ->
		{
			if (!r.ok())
			{
				log.debug("Player sync to the clan site failed: {}", r.errorMessage());
			}
		});
	}

	/** POST /api/plugin/events/{id}/checkin {code} -> {checkedIn, name} or {error, codeRequired}. */
	void checkIn(String eventId, @Nullable String code, Consumer<Result<CheckInResponse>> callback)
	{
		// Plain HashMap: the client's Gson can't serialize Collections' private
		// map classes on newer Java versions.
		Map<String, String> body = new HashMap<>();
		if (code != null && !code.trim().isEmpty())
		{
			body.put("code", code.trim());
		}
		Request.Builder request = authed("api", "plugin", "events", eventId, "checkin");
		if (request != null)
		{
			request.post(json(body));
		}
		send(request, CheckInResponse.class, callback);
	}

	/** DELETE /api/plugin/events/{id}/checkin -> {removed} or {error}. */
	void removeCheckIn(String eventId, Consumer<Result<RemoveCheckInResponse>> callback)
	{
		Request.Builder request = authed("api", "plugin", "events", eventId, "checkin");
		if (request != null)
		{
			request.delete();
		}
		send(request, RemoveCheckInResponse.class, callback);
	}

	// ---------------------------------------------------------------------
	// Staff endpoints (Bearer token + a site permission; 403 otherwise)
	// ---------------------------------------------------------------------

	/** GET /api/plugin/admin/payouts (manage_payouts) -> {payouts: [...]}. */
	void fetchAdminPayouts(Consumer<Result<AdminPayoutsResponse>> callback)
	{
		send(authed("api", "plugin", "admin", "payouts"), AdminPayoutsResponse.class, callback);
	}

	/**
	 * POST /api/plugin/admin/payouts/{id}/mark-paid (manage_payouts), as
	 * multipart with an optional "screenshot" JPEG part -> {paid, screenshotUploaded}
	 * or {error, needsScreenshot}.
	 */
	void markPayoutPaid(String payoutId, @Nullable byte[] screenshotJpeg, Consumer<Result<MarkPaidResponse>> callback)
	{
		MultipartBody.Builder body = new MultipartBody.Builder().setType(MultipartBody.FORM);
		if (screenshotJpeg != null && screenshotJpeg.length > 0)
		{
			body.addFormDataPart("screenshot", "payout-proof.jpg", RequestBody.create(MediaType.parse("image/jpeg"), screenshotJpeg));
		}
		else
		{
			// A multipart body needs at least one part; the site ignores this one.
			body.addFormDataPart("screenshot", "");
		}
		Request.Builder request = authed("api", "plugin", "admin", "payouts", payoutId, "mark-paid");
		if (request != null)
		{
			request.post(body.build());
		}
		send(request, MarkPaidResponse.class, callback);
	}

	/** GET /api/plugin/admin/ingame-events (manage_events) -> {events: [...]}. */
	void fetchIngameEvents(Consumer<Result<IngameEventsResponse>> callback)
	{
		send(authed("api", "plugin", "admin", "ingame-events"), IngameEventsResponse.class, callback);
	}

	/** POST /api/plugin/admin/ingame-events/{id}/mark-added (manage_events) -> {marked}. */
	void markIngameEventAdded(String eventId, Consumer<Result<MarkIngameAddedResponse>> callback)
	{
		Request.Builder request = authed("api", "plugin", "admin", "ingame-events", eventId, "mark-added");
		if (request != null)
		{
			request.post(RequestBody.create(JSON, "{}"));
		}
		send(request, MarkIngameAddedResponse.class, callback);
	}

	/** POST /api/plugin/admin/settings {clanName, theme} (manage_plugin_settings) -> {saved, branding}. */
	void saveClanSettings(String clanName, String themeKey, Consumer<Result<SaveSettingsResponse>> callback)
	{
		Map<String, String> body = new HashMap<>();
		body.put("clanName", clanName);
		body.put("theme", themeKey);
		Request.Builder request = authed("api", "plugin", "admin", "settings");
		if (request != null)
		{
			request.post(json(body));
		}
		send(request, SaveSettingsResponse.class, callback);
	}
}
