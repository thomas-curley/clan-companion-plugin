package com.gn0mehome;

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
 * Every call to the Gn0me Home site's /api/plugin/* routes. Uses RuneLite's
 * injected OkHttpClient and Gson (never new instances), and every request is
 * sent with enqueue() so nothing ever blocks the client thread or RuneLite's
 * shared executor. Callbacks run on OkHttp's dispatcher thread: callers must
 * hop to the EDT (SwingUtilities.invokeLater) before touching Swing, and to
 * the client thread before touching game state.
 *
 * The linked-client token is only ever placed in the Authorization header.
 * It is never logged.
 */
@Slf4j
@Singleton
public class ClanSiteApiClient
{
	/**
	 * The site's canonical origin. The bare gn0mehome.com domain answers with
	 * a 307 redirect to www, and OkHttp neither follows a 307 for a POST nor
	 * keeps the Authorization header across a host change, so this must be
	 * the www host.
	 */
	static final HttpUrl SITE_URL = HttpUrl.get("https://www.gn0mehome.com");

	private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

	private final OkHttpClient httpClient;
	private final Gson gson;
	private final Gn0meHomeConfig config;

	@Inject
	public ClanSiteApiClient(OkHttpClient httpClient, Gson gson, Gn0meHomeConfig config)
	{
		this.httpClient = httpClient;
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

		Result(int status, @Nullable T body)
		{
			this.status = status;
			this.body = body;
		}

		boolean reachable()
		{
			return status != 0;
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
			if (!reachable())
			{
				return "couldn't reach the site";
			}
			if (status == 429)
			{
				return "too many requests -- try again in a minute";
			}
			return "unexpected response from the site (status " + status + ")";
		}
	}

	static String siteUrl(String path)
	{
		return SITE_URL.toString().replaceAll("/$", "") + path;
	}

	boolean isLinked()
	{
		return !token().isEmpty();
	}

	private String token()
	{
		String token = config.apiKey();
		return token == null ? "" : token.trim();
	}

	private HttpUrl.Builder url(String... pathSegments)
	{
		HttpUrl.Builder b = SITE_URL.newBuilder();
		for (String segment : pathSegments)
		{
			b.addPathSegment(segment);
		}
		return b;
	}

	private Request.Builder authed(HttpUrl url)
	{
		return new Request.Builder().url(url).header("Authorization", "Bearer " + token());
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
	 * permission) the member should see.
	 */
	private <T extends ApiResponse> void send(Request request, Class<T> type, Consumer<Result<T>> callback)
	{
		httpClient.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("Gn0me Home request to {} failed", request.url().encodedPath(), e);
				deliver(callback, new Result<>(0, null));
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				T body = null;
				try (ResponseBody responseBody = response.body())
				{
					if (responseBody != null)
					{
						body = gson.fromJson(responseBody.charStream(), type);
					}
				}
				catch (JsonParseException e)
				{
					log.debug("Gn0me Home response from {} wasn't the expected JSON (status {})",
						request.url().encodedPath(), response.code());
				}
				if (!response.isSuccessful())
				{
					log.debug("Gn0me Home request to {} returned status {}", request.url().encodedPath(), response.code());
				}
				deliver(callback, new Result<>(response.code(), body));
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
			log.warn("Error handling a Gn0me Home response", e);
		}
	}

	// ---------------------------------------------------------------------
	// Linking (no token yet)
	// ---------------------------------------------------------------------

	/** Linking step 1: POST /api/plugin/link/start {clientSecret} -> 201 {code, expiresAt, linkUrl}. */
	void startLink(String clientSecret, Consumer<Result<LinkStartResponse>> callback)
	{
		Request request = new Request.Builder()
			.url(url("api", "plugin", "link", "start").build())
			.post(json(singleton("clientSecret", clientSecret)))
			.build();
		send(request, LinkStartResponse.class, callback);
	}

	/**
	 * Linking step 3: GET /api/plugin/link/poll?code=... with X-Client-Secret.
	 * Returns {status: pending|approved|consumed|expired|invalid}; the first
	 * approved poll also carries the gohpat_ token, exactly once.
	 */
	void pollLink(String code, String clientSecret, Consumer<Result<LinkPollResponse>> callback)
	{
		Request request = new Request.Builder()
			.url(url("api", "plugin", "link", "poll").addQueryParameter("code", code).build())
			.header("X-Client-Secret", clientSecret)
			.build();
		send(request, LinkPollResponse.class, callback);
	}

	// ---------------------------------------------------------------------
	// Member endpoints (Bearer token)
	// ---------------------------------------------------------------------

	/** GET /api/plugin/reminders: the digest the panel is built from. A 401 means the token is dead. */
	void fetchReminders(Consumer<Result<RemindersResponse>> callback)
	{
		send(authed(url("api", "plugin", "reminders").build()).build(), RemindersResponse.class, callback);
	}

	/** POST /api/plugin/events {eventType, detail, clientEventId}. Fire and forget. */
	void postEvent(String eventType, Map<String, Object> detail, @Nullable String clientEventId)
	{
		Request request = authed(url("api", "plugin", "events").build())
			.post(json(new PluginEventRequest(eventType, detail, clientEventId)))
			.build();
		send(request, ApiResponse.class, r ->
		{
			if (!r.ok())
			{
				log.debug("Reporting {} to Gn0me Home failed: {}", eventType, r.errorMessage());
			}
		});
	}

	/** POST /api/plugin/sync {accountType, combatLevel, totalLevel, totalXp}. Fire and forget. */
	void postSync(PlayerSyncRequest payload)
	{
		Request request = authed(url("api", "plugin", "sync").build())
			.post(json(payload))
			.build();
		send(request, ApiResponse.class, r ->
		{
			if (!r.ok())
			{
				log.debug("Player sync to Gn0me Home failed: {}", r.errorMessage());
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
		Request request = authed(url("api", "plugin", "events", eventId, "checkin").build())
			.post(json(body))
			.build();
		send(request, CheckInResponse.class, callback);
	}

	/** DELETE /api/plugin/events/{id}/checkin -> {removed} or {error}. */
	void removeCheckIn(String eventId, Consumer<Result<RemoveCheckInResponse>> callback)
	{
		Request request = authed(url("api", "plugin", "events", eventId, "checkin").build())
			.delete()
			.build();
		send(request, RemoveCheckInResponse.class, callback);
	}

	// ---------------------------------------------------------------------
	// Staff endpoints (Bearer token + a site permission; 403 otherwise)
	// ---------------------------------------------------------------------

	/** GET /api/plugin/admin/payouts (manage_payouts) -> {payouts: [...]}. */
	void fetchAdminPayouts(Consumer<Result<AdminPayoutsResponse>> callback)
	{
		send(authed(url("api", "plugin", "admin", "payouts").build()).build(), AdminPayoutsResponse.class, callback);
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
		Request request = authed(url("api", "plugin", "admin", "payouts", payoutId, "mark-paid").build())
			.post(body.build())
			.build();
		send(request, MarkPaidResponse.class, callback);
	}

	/** GET /api/plugin/admin/ingame-events (manage_events) -> {events: [...]}. */
	void fetchIngameEvents(Consumer<Result<IngameEventsResponse>> callback)
	{
		send(authed(url("api", "plugin", "admin", "ingame-events").build()).build(), IngameEventsResponse.class, callback);
	}

	/** POST /api/plugin/admin/ingame-events/{id}/mark-added (manage_events) -> {marked}. */
	void markIngameEventAdded(String eventId, Consumer<Result<MarkIngameAddedResponse>> callback)
	{
		Request request = authed(url("api", "plugin", "admin", "ingame-events", eventId, "mark-added").build())
			.post(RequestBody.create(JSON, "{}"))
			.build();
		send(request, MarkIngameAddedResponse.class, callback);
	}

	/** POST /api/plugin/admin/settings {clanName, theme} (manage_plugin_settings) -> {saved, branding}. */
	void saveClanSettings(String clanName, String themeKey, Consumer<Result<SaveSettingsResponse>> callback)
	{
		Map<String, String> body = new HashMap<>();
		body.put("clanName", clanName);
		body.put("theme", themeKey);
		Request request = authed(url("api", "plugin", "admin", "settings").build())
			.post(json(body))
			.build();
		send(request, SaveSettingsResponse.class, callback);
	}
}
