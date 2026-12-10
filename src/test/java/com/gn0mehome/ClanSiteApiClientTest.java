package com.gn0mehome;

import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.Test;

/**
 * Checks every request against the routes in goh-site's app/api/plugin/ and
 * every response shape the plugin parses. A fake responder sits in front of
 * OkHttp, so nothing touches the network. (Test-only Gson/OkHttp instances:
 * the plugin itself only uses RuneLite's injected ones.)
 */
public class ClanSiteApiClientTest
{
	private static final String TOKEN = "gohpat_0123456789abcdef";

	private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
	private int nextStatus;
	private String nextBody;
	private String apiKey;
	private ClanSiteApiClient api;

	@Before
	public void setUp()
	{
		apiKey = TOKEN;
		OkHttpClient http = new OkHttpClient.Builder()
			.addInterceptor(chain ->
			{
				requests.add(chain.request());
				return new Response.Builder()
					.request(chain.request())
					.protocol(Protocol.HTTP_1_1)
					.code(nextStatus)
					.message("test")
					.body(ResponseBody.create(MediaType.parse("application/json"), nextBody))
					.build();
			})
			.build();
		Gn0meHomeConfig config = new Gn0meHomeConfig()
		{
			@Override
			public String apiKey()
			{
				return apiKey;
			}
		};
		api = new ClanSiteApiClient(http, new Gson(), config);
	}

	private void respond(int status, String body)
	{
		nextStatus = status;
		nextBody = body;
	}

	private <T extends ClanSiteApiClient.ApiResponse> ClanSiteApiClient.Result<T> await(Consumer<Consumer<ClanSiteApiClient.Result<T>>> call) throws InterruptedException
	{
		CountDownLatch done = new CountDownLatch(1);
		AtomicReference<ClanSiteApiClient.Result<T>> result = new AtomicReference<>();
		call.accept(r ->
		{
			result.set(r);
			done.countDown();
		});
		assertTrue("callback never ran", done.await(5, TimeUnit.SECONDS));
		return result.get();
	}

	private Request lastRequest()
	{
		return requests.get(requests.size() - 1);
	}

	private static String bodyOf(Request request) throws Exception
	{
		Buffer buffer = new Buffer();
		request.body().writeTo(buffer);
		return buffer.readUtf8();
	}

	@Test
	public void usesTheCanonicalWwwHost()
	{
		// gn0mehome.com 307-redirects to www; OkHttp would drop the token on
		// that hop and won't follow a 307 for POST at all.
		assertEquals("https://www.gn0mehome.com/plugin/link", ClanSiteApiClient.siteUrl("/plugin/link"));
	}

	@Test
	public void linkStartSendsClientSecretWithoutToken() throws Exception
	{
		respond(201, "{\"code\":\"ABCD2345\",\"expiresAt\":\"2026-12-10T17:00:00Z\",\"linkUrl\":\"https://www.gn0mehome.com/plugin/link?code=ABCD2345\"}");
		ClanSiteApiClient.Result<LinkStartResponse> r = await(cb -> api.startLink("secret-secret-secret", cb));

		Request req = lastRequest();
		assertEquals("POST", req.method());
		assertEquals("https://www.gn0mehome.com/api/plugin/link/start", req.url().toString());
		assertNull(req.header("Authorization"));
		assertEquals("{\"clientSecret\":\"secret-secret-secret\"}", bodyOf(req));
		assertTrue(r.ok());
		assertEquals("ABCD2345", r.body.code);
		assertEquals("https://www.gn0mehome.com/plugin/link?code=ABCD2345", r.body.linkUrl);
	}

	@Test
	public void linkStartRateLimitShowsSiteMessage() throws Exception
	{
		respond(429, "{\"error\":\"Too many linking attempts from this connection. Try again later.\"}");
		ClanSiteApiClient.Result<LinkStartResponse> r = await(cb -> api.startLink("secret-secret-secret", cb));
		assertFalse(r.ok());
		assertEquals("Too many linking attempts from this connection. Try again later.", r.errorMessage());
	}

	@Test
	public void linkPollEncodesCodeAndSendsSecretHeader() throws Exception
	{
		respond(200, "{\"status\":\"approved\",\"token\":\"" + TOKEN + "\"}");
		ClanSiteApiClient.Result<LinkPollResponse> r = await(cb -> api.pollLink("AB&CD", "the-secret", cb));

		Request req = lastRequest();
		assertEquals("GET", req.method());
		assertEquals("/api/plugin/link/poll", req.url().encodedPath());
		assertEquals("AB&CD", req.url().queryParameter("code"));
		assertEquals("the-secret", req.header("X-Client-Secret"));
		assertNull(req.header("Authorization"));
		assertEquals("approved", r.body.status);
		assertEquals(TOKEN, r.body.token);
	}

	@Test
	public void linkPollInvalidIs404WithStatus() throws Exception
	{
		respond(404, "{\"status\":\"invalid\"}");
		ClanSiteApiClient.Result<LinkPollResponse> r = await(cb -> api.pollLink("ABCD2345", "s", cb));
		assertEquals(404, r.status);
		assertEquals("invalid", r.body.status);
	}

	@Test
	public void remindersParsesTheSitesDigest() throws Exception
	{
		respond(200, "{\"member\":{\"rsn\":\"Gnome Child\",\"clanRank\":\"sapphire\",\"points\":42},"
			+ "\"events\":[{\"id\":\"e1\",\"title\":\"Barb Fishing\",\"startTime\":\"2026-12-11T20:00:00Z\",\"world\":444,"
			+ "\"meetLocation\":\"Otto\",\"signedUp\":true,\"description\":null,\"requirements\":null,\"prizePool\":\"5m\","
			+ "\"hostRsn\":\"Host\",\"requiresCode\":true}],"
			+ "\"myPendingPrizes\":[{\"prize\":\"5m\",\"competition\":\"SOTW\"}],"
			+ "\"admin\":{\"unpaidPayoutsCount\":2,\"unpaidPayoutsTotal\":\"2 unpaid\",\"pendingGnomieReviews\":1,\"pendingTestimonials\":0},"
			+ "\"branding\":{\"clanName\":\"Gn0me Home\",\"theme\":\"moss\",\"configured\":true,\"canConfigure\":false},"
			+ "\"announcements\":[{\"id\":\"a1\",\"title\":\"Hi\",\"snippet\":\"...\",\"pinned\":true,\"createdAt\":\"2026-12-01T00:00:00Z\"}],"
			+ "\"competitions\":[{\"womId\":7,\"title\":\"SOTW\",\"metric\":\"fishing\",\"metrics\":[\"fishing\"],\"kind\":\"sotw\","
			+ "\"endsAt\":\"2026-12-14T00:00:00Z\",\"participantCount\":12,"
			+ "\"standings\":[{\"rank\":1,\"rsn\":\"Gnome Child\",\"gained\":100000,\"isMe\":true}],"
			+ "\"myPlacement\":{\"rank\":1,\"rsn\":\"Gnome Child\",\"gained\":100000}}]}");
		ClanSiteApiClient.Result<RemindersResponse> r = await(api::fetchReminders);

		Request req = lastRequest();
		assertEquals("GET", req.method());
		assertEquals("https://www.gn0mehome.com/api/plugin/reminders", req.url().toString());
		assertEquals("Bearer " + TOKEN, req.header("Authorization"));

		RemindersResponse d = r.body;
		assertEquals(42, d.member.points);
		assertEquals("e1", d.events.get(0).id);
		assertEquals(Integer.valueOf(444), d.events.get(0).world);
		assertTrue(d.events.get(0).requiresCode);
		assertEquals("SOTW", d.myPendingPrizes.get(0).competition);
		assertEquals(1, d.admin.pendingGnomieReviews);
		assertEquals("moss", d.branding.theme);
		assertNull("goh-site doesn't send tabs; null means show everything", d.tabs);
		assertEquals(1, d.competitions.get(0).myPlacement.rank);
	}

	@Test
	public void remindersReportsUnauthorized() throws Exception
	{
		respond(401, "{\"error\":\"Unauthorized\"}");
		ClanSiteApiClient.Result<RemindersResponse> r = await(api::fetchReminders);
		assertEquals(401, r.status);
		assertFalse(r.ok());
	}

	@Test
	public void eventReportMatchesTheEventsRoute() throws Exception
	{
		respond(200, "{\"accepted\":true}");
		Map<String, Object> detail = new HashMap<>();
		detail.put("tier", "elite");
		api.postEvent("clue_scroll", detail, "uuid-1");
		waitForRequests(1);

		Request req = lastRequest();
		assertEquals("POST", req.method());
		assertEquals("/api/plugin/events", req.url().encodedPath());
		assertEquals("Bearer " + TOKEN, req.header("Authorization"));
		String body = bodyOf(req);
		assertTrue(body, body.contains("\"eventType\":\"clue_scroll\""));
		assertTrue(body, body.contains("\"detail\":{\"tier\":\"elite\"}"));
		assertTrue(body, body.contains("\"clientEventId\":\"uuid-1\""));
	}

	@Test
	public void syncMatchesTheSyncRoute() throws Exception
	{
		respond(200, "{\"synced\":true}");
		api.postSync(new PlayerSyncRequest("group_ironman", 126, 2376, 4_600_000_000L));
		waitForRequests(1);

		Request req = lastRequest();
		assertEquals("/api/plugin/sync", req.url().encodedPath());
		assertEquals("{\"accountType\":\"group_ironman\",\"combatLevel\":126,\"totalLevel\":2376,\"totalXp\":4600000000}", bodyOf(req));
	}

	@Test
	public void checkInSendsCodeAndParsesWrongCode() throws Exception
	{
		respond(403, "{\"error\":\"That check-in code isn't right.\",\"codeRequired\":true}");
		ClanSiteApiClient.Result<CheckInResponse> r = await(cb -> api.checkIn("ev 1", " gnome ", cb));

		Request req = lastRequest();
		assertEquals("POST", req.method());
		assertEquals("/api/plugin/events/ev%201/checkin", req.url().encodedPath());
		assertEquals("{\"code\":\"gnome\"}", bodyOf(req));
		assertFalse(r.ok());
		assertTrue(r.body.codeRequired);
		assertEquals("That check-in code isn't right.", r.errorMessage());
	}

	@Test
	public void checkInSuccess() throws Exception
	{
		respond(200, "{\"checkedIn\":true,\"name\":\"Gnome Child\"}");
		ClanSiteApiClient.Result<CheckInResponse> r = await(cb -> api.checkIn("ev1", null, cb));
		assertEquals("{}", bodyOf(lastRequest()));
		assertTrue(r.ok());
		assertTrue(r.body.checkedIn);
		assertEquals("Gnome Child", r.body.name);
	}

	@Test
	public void removeCheckInIsDelete() throws Exception
	{
		respond(200, "{\"removed\":true}");
		ClanSiteApiClient.Result<RemoveCheckInResponse> r = await(cb -> api.removeCheckIn("ev1", cb));
		assertEquals("DELETE", lastRequest().method());
		assertTrue(r.body.removed);
	}

	@Test
	public void adminRoutes() throws Exception
	{
		respond(200, "{\"payouts\":[{\"id\":\"p1\",\"recipientRsn\":\"Gnome Child\",\"prize\":\"5m\",\"competition\":\"SOTW\"}]}");
		ClanSiteApiClient.Result<AdminPayoutsResponse> payouts = await(api::fetchAdminPayouts);
		assertEquals("/api/plugin/admin/payouts", lastRequest().url().encodedPath());
		assertEquals("p1", payouts.body.payouts.get(0).id);

		respond(200, "{\"events\":[{\"id\":\"e1\",\"title\":\"Bingo\",\"world\":444,\"addedIngame\":false,\"osrsType\":\"Skilling\","
			+ "\"osrsSubtype\":\"None\",\"osrsActivity\":\"\",\"osrsJoinRank\":\"\",\"osrsDurationDays\":1,\"dateStr\":\"11-Dec-2026\",\"timeStr\":\"20:00\"}]}");
		ClanSiteApiClient.Result<IngameEventsResponse> events = await(api::fetchIngameEvents);
		assertEquals("/api/plugin/admin/ingame-events", lastRequest().url().encodedPath());
		assertEquals("11-Dec-2026", events.body.events.get(0).dateStr);

		respond(200, "{\"marked\":true}");
		ClanSiteApiClient.Result<MarkIngameAddedResponse> marked = await(cb -> api.markIngameEventAdded("e1", cb));
		assertEquals("/api/plugin/admin/ingame-events/e1/mark-added", lastRequest().url().encodedPath());
		assertTrue(marked.body.marked);

		respond(200, "{\"saved\":true,\"branding\":{\"clanName\":\"Gn0me Home\",\"theme\":\"tide\",\"configured\":true}}");
		ClanSiteApiClient.Result<SaveSettingsResponse> saved = await(cb -> api.saveClanSettings("Gn0me Home", "tide", cb));
		assertEquals("/api/plugin/admin/settings", lastRequest().url().encodedPath());
		String body = bodyOf(lastRequest());
		assertTrue(body, body.contains("\"clanName\":\"Gn0me Home\"") && body.contains("\"theme\":\"tide\""));
		assertTrue(saved.body.saved);

		respond(403, "{\"error\":\"Forbidden\"}");
		ClanSiteApiClient.Result<AdminPayoutsResponse> forbidden = await(api::fetchAdminPayouts);
		assertEquals("Forbidden", forbidden.errorMessage());
	}

	@Test
	public void markPaidWithAndWithoutScreenshot() throws Exception
	{
		respond(200, "{\"paid\":true,\"screenshotUploaded\":true}");
		ClanSiteApiClient.Result<MarkPaidResponse> withShot = await(cb -> api.markPayoutPaid("p1", new byte[]{1, 2, 3}, cb));
		Request req = lastRequest();
		assertEquals("/api/plugin/admin/payouts/p1/mark-paid", req.url().encodedPath());
		assertTrue(req.body().contentType().toString().startsWith("multipart/form-data"));
		assertTrue(bodyOf(req).contains("filename=\"payout-proof.jpg\""));
		assertTrue(withShot.body.screenshotUploaded);

		// Without a screenshot the body must still be valid multipart
		// (OkHttp refuses an empty one).
		respond(400, "{\"error\":\"A payment screenshot is required.\",\"needsScreenshot\":true}");
		ClanSiteApiClient.Result<MarkPaidResponse> noShot = await(cb -> api.markPayoutPaid("p1", null, cb));
		assertTrue(noShot.body.needsScreenshot);
		assertFalse(noShot.ok());
	}

	@Test
	public void nonJsonResponseGivesStatusMessage() throws Exception
	{
		respond(502, "<html>Bad gateway</html>");
		ClanSiteApiClient.Result<RemindersResponse> r = await(api::fetchReminders);
		assertNull(r.body);
		assertEquals("unexpected response from the site (status 502)", r.errorMessage());
	}

	@Test
	public void notLinkedWithoutToken()
	{
		apiKey = "  ";
		assertFalse(api.isLinked());
		apiKey = TOKEN;
		assertTrue(api.isLinked());
	}

	private void waitForRequests(int count) throws InterruptedException
	{
		long deadline = System.currentTimeMillis() + 5000;
		while (requests.size() < count && System.currentTimeMillis() < deadline)
		{
			Thread.yield();
		}
		assertEquals(count, requests.size());
	}
}
