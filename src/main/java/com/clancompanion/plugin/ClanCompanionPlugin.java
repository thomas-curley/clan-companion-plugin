package com.clancompanion.plugin;

import com.google.inject.Provides;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import javax.inject.Inject;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.NPC;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.widgets.Widget;
import okhttp3.HttpUrl;
import net.runelite.client.Notifier;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.DrawManager;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.LinkBrowser;
import net.runelite.client.util.Text;

/**
 * Companion plugin for a clan website that serves the Clan Companion plugin
 * API (/api/plugin/*). Nothing about any particular clan is compiled in: each
 * member enters their clan website's address, and the clan's name and colour
 * theme come from that website.
 *
 * Every few minutes it fetches a digest from the site (upcoming events,
 * announcements, competitions, this member's pending prizes and, for staff,
 * an admin backlog) and shows it in a sidebar panel. It also reports the
 * logged-in player's own achievements (level-ups, quests, boss KC milestones,
 * clues, pets) so the site can award clan points.
 *
 * Only the logged-in player's own data is ever sent. Every network call is
 * asynchronous (see ClanSiteApiClient); nothing here blocks the client thread.
 */
@Slf4j
@PluginDescriptor(
	name = "Clan Companion",
	description = "Connects to your clan's website: event reminders and check-in, clan points, prizes and staff tools",
	tags = {"clan", "companion", "events", "reminders", "points", "payouts", "website"}
)
public class ClanCompanionPlugin extends Plugin implements ClanCompanionPanel.CheckInListener, ClanCompanionPanel.AdminListener, ClanCompanionPanel.LinkListener
{
	static final String CONFIG_GROUP = "clancompanion";

	/** Player data sync cadence. Summary stats only change slowly. */
	private static final int SYNC_INTERVAL_MINUTES = 30;
	/** Link polling: every few seconds, only while a link is in progress, and never past the code's 10-minute life. */
	private static final int LINK_POLL_SECONDS = 3;
	private static final int LINK_TIMEOUT_SECONDS = 11 * 60;
	/** A pet's follower NPC appears a tick or two after the chat message. */
	private static final int PET_FOLLOWER_WAIT_TICKS = 3;

	@Inject
	private ClanCompanionConfig config;

	@Inject
	private ClanSiteApiClient apiClient;

	@Inject
	private Notifier notifier;

	@Inject
	private ScheduledExecutorService executor;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private DrawManager drawManager;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private ConfigManager configManager;

	@Inject
	private InGameEventsReader ingameEventsReader;

	@Inject
	private IngameEventGuideOverlay guideOverlay;

	private ClanCompanionPanel panel;
	private NavigationButton navButton;
	private ScheduledFuture<?> pollTask;
	private ScheduledFuture<?> syncTask;
	private final PluginEventTracker tracker = new PluginEventTracker();

	// The in-progress guided in-game event creation, if any -- one at a
	// time. Read by both the GameTick handler below (auto-advance/complete)
	// and the overlay (what to highlight); the overlay only draws, it never
	// mutates this.
	private IngameEventGuide activeGuide;

	// Clan-wide branding as last served by the site (see RemindersResponse.Branding).
	private volatile RemindersResponse.Branding branding;

	// In-flight client linking; null when idle.
	private ScheduledFuture<?> linkTask;
	private ScheduledFuture<?> linkTimeout;

	// Ticks left before reading the new pet's name from the local player's
	// follower; -1 when no pet message is pending. Client thread only.
	private int petFollowerTicks = -1;

	// Keyed by event id / a "competition|prize" string so the same item
	// doesn't re-notify on every poll -- only genuinely new ones do.
	private final Set<String> notifiedEventIds = new HashSet<>();
	private final Set<String> notifiedPrizeKeys = new HashSet<>();
	private final Set<String> notifiedAnnouncementIds = new HashSet<>();
	// Announcements already live when the plugin starts aren't "new" to the
	// member -- only ones that appear on a later poll get a toast.
	private boolean announcementsSeeded;
	private String lastAdminSignature;

	/** Prefix for every tray notification: the clan's name as the site serves it. */
	private String brand()
	{
		RemindersResponse.Branding b = branding;
		return b != null && b.clanName != null && !b.clanName.trim().isEmpty() ? b.clanName.trim() : "Clan Companion";
	}

	@Provides
	ClanCompanionConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(ClanCompanionConfig.class);
	}

	@Override
	protected void startUp()
	{
		panel = new ClanCompanionPanel(config, this, this, this, this::poll);
		navButton = NavigationButton.builder()
			.tooltip("Clan Companion")
			.icon(buildIcon())
			.priority(6)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);
		overlayManager.add(guideOverlay);

		schedulePolling();
		syncTask = executor.scheduleWithFixedDelay(this::sync, 1, SYNC_INTERVAL_MINUTES, TimeUnit.MINUTES);
	}

	@Override
	protected void shutDown()
	{
		if (pollTask != null)
		{
			pollTask.cancel(false);
			pollTask = null;
		}
		if (syncTask != null)
		{
			syncTask.cancel(false);
			syncTask = null;
		}
		cancelLink();
		clientToolbar.removeNavigation(navButton);
		overlayManager.remove(guideOverlay);
		guideOverlay.setGuide(null);
		activeGuide = null;
		petFollowerTicks = -1;
		resetClanState();
	}

	private synchronized void resetClanState()
	{
		branding = null;
		notifiedEventIds.clear();
		notifiedPrizeKeys.clear();
		notifiedAnnouncementIds.clear();
		announcementsSeeded = false;
		lastAdminSignature = null;
	}

	// A small drawn icon, so the plugin ships without needing artwork.
	private static BufferedImage buildIcon()
	{
		BufferedImage icon = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = icon.createGraphics();
		g.setColor(new Color(90, 156, 90));
		g.fillOval(1, 1, 14, 14);
		g.dispose();
		return icon;
	}

	private void schedulePolling()
	{
		if (pollTask != null)
		{
			pollTask.cancel(false);
		}
		// The config's @Range already enforces this; the floor is repeated
		// here so a hand-edited settings file can't make it poll faster.
		int intervalMinutes = Math.max(5, config.pollIntervalMinutes());
		pollTask = executor.scheduleWithFixedDelay(this::poll, 0, intervalMinutes, TimeUnit.MINUTES);
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!CONFIG_GROUP.equals(event.getGroup()))
		{
			return;
		}
		if ("siteUrl".equals(event.getKey()))
		{
			// A different website: anything shown came from the old one, and
			// a link in progress belongs to it. The old token is never sent to
			// the new site (ClanSiteApiClient only sends a token to the site
			// that issued it), so the member simply links again.
			cancelLink();
			resetClanState();
			SwingUtilities.invokeLater(panel::resetForRelink);
			schedulePolling();
			return;
		}
		SwingUtilities.invokeLater(panel::refreshFromConfig);
		// A new interval, or a key that was just set or cleared: start a
		// fresh schedule (which polls straight away). Notification toggles
		// don't need another request.
		if ("pollIntervalMinutes".equals(event.getKey()) || "apiKey".equals(event.getKey()))
		{
			schedulePolling();
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		if (event.getGameState() == GameState.LOGGED_IN)
		{
			tracker.onLogin();
			tracker.seedQuestBaseline(client);
		}
	}

	/**
	 * Two jobs, both on the client thread: finishing a pending pet report
	 * once its follower has appeared, and driving the in-game event creation
	 * guide.
	 *
	 * The guide moves one explicit phase at a time (see
	 * IngameEventGuide.Phase), never highlighting more than one button or
	 * field at once. syncGuidePhaseToLiveState fast-forwards past whatever
	 * the admin already had open; FIELDS auto-advances as each field's live
	 * text starts matching the target, and FINAL_CREATE watches for the event
	 * to appear in the live list before closing the loop on the site.
	 * OPEN_PANEL/EDIT_MODE/CLICK_CREATE advance via the panel's Next button.
	 * All read-only: it never clicks or types anything.
	 */
	@Subscribe
	public void onGameTick(GameTick event)
	{
		if (petFollowerTicks >= 0 && petFollowerTicks-- == 0)
		{
			reportPet();
		}

		if (activeGuide == null)
		{
			return;
		}

		syncGuidePhaseToLiveState();

		if (activeGuide.isOnCreateStep())
		{
			List<InGameEventsReader.InGameEventRow> rows = ingameEventsReader.readOpenList();
			if (rows != null && InGameEventsReader.isPresentIn(activeGuide.event, rows))
			{
				String eventId = activeGuide.event.id;
				activeGuide = null;
				guideOverlay.setGuide(null);
				SwingUtilities.invokeLater(() -> panel.setGuideStep(null));
				confirmIngameEventAdded(eventId);
			}
			return;
		}

		if (activeGuide.phase == IngameEventGuide.Phase.EDIT_MODE)
		{
			// No direct "is Edit Mode on" signal exists, so watch for the
			// buttons' observable state to change from what it was when
			// this step started -- the toggle visibly alters them (Create
			// goes from greyed-out to active), and that's what this catches.
			String snapshot = editModeStateSnapshot();
			if (snapshot == null)
			{
				return;
			}
			if (activeGuide.editModeSnapshot == null)
			{
				activeGuide.editModeSnapshot = snapshot;
			}
			else if (!snapshot.equals(activeGuide.editModeSnapshot))
			{
				advanceGuide();
			}
			return;
		}

		if (activeGuide.phase != IngameEventGuide.Phase.FIELDS)
		{
			return;
		}

		IngameEventGuideField field = activeGuide.currentField();
		if (field == null)
		{
			return;
		}
		Widget widget = client.getWidget(field.fieldWidgetId);
		String target = field.targetValue(activeGuide.event);
		String current = widget != null ? widget.getText() : null;
		if (target != null && !target.trim().isEmpty() && current != null && target.trim().equalsIgnoreCase(current.trim()))
		{
			advanceGuide();
		}
	}

	/**
	 * Must be called on the client thread. Only ever moves the guide
	 * forward, past whatever's already visibly done live -- never regresses
	 * it, so closing a popup mid-step doesn't bump the guide backward.
	 */
	private void syncGuidePhaseToLiveState()
	{
		IngameEventGuide.Phase before = activeGuide.phase;

		if (activeGuide.phase == IngameEventGuide.Phase.OPEN_PANEL
			&& (client.getWidget(InterfaceID.ClansEvents.EDIT) != null || client.getWidget(InterfaceID.ClansEvents.CREATE) != null))
		{
			activeGuide.phase = IngameEventGuide.Phase.EDIT_MODE;
		}
		if ((activeGuide.phase == IngameEventGuide.Phase.EDIT_MODE || activeGuide.phase == IngameEventGuide.Phase.CLICK_CREATE)
			&& client.getWidget(InterfaceID.ClansEventsCreate.TYPE) != null)
		{
			activeGuide.phase = IngameEventGuide.Phase.FIELDS;
		}

		if (activeGuide.phase != before)
		{
			activeGuide.editModeSnapshot = null;
			SwingUtilities.invokeLater(() -> panel.setGuideStep(guideStep(activeGuide)));
		}
	}

	/**
	 * Observable state of the events list's Edit Mode and Create buttons,
	 * as one comparable string -- label text, registered menu actions,
	 * whether a click listener's attached, and opacity. Deliberately
	 * excludes sprite id and text colour, which many OSRS buttons change on
	 * mere mouse hover and would false-trigger the advance. Null if the
	 * list isn't open. Must be called on the client thread.
	 */
	private String editModeStateSnapshot()
	{
		Widget edit = client.getWidget(InterfaceID.ClansEvents.EDIT);
		Widget create = client.getWidget(InterfaceID.ClansEvents.CREATE);
		if (edit == null && create == null)
		{
			return null;
		}
		return widgetStateKey(edit) + "||" + widgetStateKey(create);
	}

	private static String widgetStateKey(Widget widget)
	{
		if (widget == null)
		{
			return "-";
		}
		String[] actions = widget.getActions();
		return widget.getText() + "|" + (actions != null ? String.join(",", actions) : "") + "|" + widget.hasListener() + "|" + widget.getOpacity();
	}

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		int realLevel = client.getRealSkillLevel(event.getSkill());
		int newLevel = tracker.onStatChanged(event.getSkill(), realLevel);
		if (newLevel < 0)
		{
			return;
		}

		Map<String, Object> detail = new HashMap<>();
		detail.put("skill", event.getSkill().getName());
		detail.put("level", newLevel);
		reportEvent("level_up", detail, null);

		if (config.notifyLevelUps())
		{
			notifier.notify(brand() + ": " + event.getSkill().getName() + " level " + newLevel + "!");
		}
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		if (event.getVarpId() != VarPlayerID.QP)
		{
			return;
		}

		for (String questName : tracker.checkNewlyFinishedQuests(client))
		{
			Map<String, Object> detail = new HashMap<>();
			detail.put("questName", questName);
			reportEvent("quest_completion", detail, null);

			if (config.notifyQuests())
			{
				notifier.notify(brand() + ": quest completed -- " + questName);
			}
		}
	}

	/**
	 * Only the player's own game messages: kill counts, clue completions and
	 * the pet message are all sent to the player who earned them. Chat from
	 * other players is never read.
	 */
	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		if (event.getType() != ChatMessageType.GAMEMESSAGE && event.getType() != ChatMessageType.SPAM)
		{
			return;
		}

		String message = Text.removeTags(event.getMessage());

		PluginEventTracker.KcMatch kc = tracker.matchKc(message);
		if (kc != null)
		{
			Map<String, Object> detail = new HashMap<>();
			detail.put("boss", kc.boss);
			detail.put("kc", kc.kc);
			reportEvent("boss_kc_milestone", detail, null);

			if (config.notifyKcMilestones())
			{
				notifier.notify(brand() + ": " + kc.kc + " " + kc.boss + " kills!");
			}
			return;
		}

		String clueTier = tracker.matchClueTier(message);
		if (clueTier != null)
		{
			Map<String, Object> detail = new HashMap<>();
			detail.put("tier", clueTier);
			reportEvent("clue_scroll", detail, UUID.randomUUID().toString());

			if (config.notifyClueScrolls())
			{
				notifier.notify(brand() + ": " + clueTier + " clue completed!");
			}
			return;
		}

		if (tracker.isPetMessage(message))
		{
			// Wait for the pet to appear as this player's follower rather
			// than guessing from nearby NPCs, which could belong to anyone.
			petFollowerTicks = PET_FOLLOWER_WAIT_TICKS;
		}
	}

	/** Client thread. Names the pet from the local player's own follower, if one appeared. */
	private void reportPet()
	{
		NPC follower = client.getFollower();
		String petName = follower != null && follower.getName() != null ? follower.getName() : "Unknown pet";

		Map<String, Object> detail = new HashMap<>();
		detail.put("petName", petName);
		reportEvent("pet_drop", detail, UUID.randomUUID().toString());

		if (config.notifyPetDrops())
		{
			notifier.notify(brand() + ": new pet -- " + petName + "!");
		}
	}

	private void reportEvent(String eventType, Map<String, Object> detail, @Nullable String clientEventId)
	{
		if (apiClient.isLinked())
		{
			apiClient.postEvent(eventType, detail, clientEventId);
		}
	}

	/**
	 * Reads the logged-in player's own summary stats on the client thread,
	 * then sends them asynchronously.
	 */
	private void sync()
	{
		if (!apiClient.isLinked())
		{
			return;
		}
		clientThread.invoke(() ->
		{
			if (client.getGameState() != GameState.LOGGED_IN || client.getLocalPlayer() == null)
			{
				return;
			}

			int combatLevel = client.getLocalPlayer().getCombatLevel();
			int totalLevel = client.getTotalLevel();
			apiClient.postSync(new PlayerSyncRequest(
				siteAccountType(client.getVarbitValue(VarbitID.IRONMAN)),
				combatLevel > 0 ? combatLevel : null,
				totalLevel > 0 ? totalLevel : null,
				client.getOverallExperience()));
		});
	}

	/**
	 * Maps the account-type varbit (0 normal, 1 ironman, 2 ultimate,
	 * 3 hardcore, 4 group, 5 hardcore group, 6 unranked group) to the values
	 * the site accepts: normal, ironman, hardcore_ironman, ultimate_ironman
	 * and group_ironman. Every group variant is reported as group_ironman so
	 * the site doesn't discard it.
	 */
	@Nullable
	static String siteAccountType(int varbitValue)
	{
		switch (varbitValue)
		{
			case 0:
				return "normal";
			case 1:
				return "ironman";
			case 2:
				return "ultimate_ironman";
			case 3:
				return "hardcore_ironman";
			case 4:
			case 5:
			case 6:
				return "group_ironman";
			default:
				return null;
		}
	}

	// ---------------------------------------------------------------------
	// Check-in (fired from panel buttons on the EDT; the request is async)
	// ---------------------------------------------------------------------

	@Override
	public void onCheckInRequested(String eventId, String code)
	{
		attemptCheckIn(eventId, code);
	}

	private void attemptCheckIn(String eventId, @Nullable String code)
	{
		apiClient.checkIn(eventId, code, r ->
		{
			CheckInResponse body = r.body;
			if (r.ok() && body.checkedIn)
			{
				notifier.notify(brand() + ": checked in" + (body.name != null ? " as " + body.name : "") + "!");
				poll();
			}
			else if (body != null && body.codeRequired && (code == null || code.trim().isEmpty()))
			{
				// The last digest thought no code was needed (an admin likely
				// added one since). Ask now and retry once.
				SwingUtilities.invokeLater(() ->
				{
					String entered = JOptionPane.showInputDialog(panel, "This event requires a check-in code:", "Check In", JOptionPane.PLAIN_MESSAGE);
					if (entered != null && !entered.trim().isEmpty())
					{
						attemptCheckIn(eventId, entered.trim());
					}
				});
			}
			else
			{
				notifier.notify(brand() + ": check-in failed -- " + r.errorMessage());
			}
		});
	}

	@Override
	public void onRemoveCheckInRequested(String eventId)
	{
		apiClient.removeCheckIn(eventId, r ->
		{
			if (r.ok() && r.body.removed)
			{
				notifier.notify(brand() + ": check-in removed.");
				poll();
			}
			else
			{
				notifier.notify(brand() + ": couldn't remove check-in -- " + r.errorMessage());
			}
		});
	}

	// ---------------------------------------------------------------------
	// Staff tools
	// ---------------------------------------------------------------------

	@Override
	public void onAdminPayoutsRequested()
	{
		apiClient.fetchAdminPayouts(r ->
		{
			List<AdminPayout> payouts = r.ok() && r.body.payouts != null ? r.body.payouts : java.util.Collections.emptyList();
			if (!r.ok())
			{
				notifier.notify(brand() + ": couldn't load payouts -- " + r.errorMessage());
			}
			// Always hand the panel a list, so it never sits on "Loading..." after an error.
			SwingUtilities.invokeLater(() -> panel.setAdminPayouts(payouts));
		});
	}

	@Override
	public void onMarkPaidRequested(String payoutId, String recipientRsn, String prize)
	{
		if (!config.attachPayoutScreenshot())
		{
			markPaid(payoutId, recipientRsn, prize, null);
			return;
		}
		// The next rendered frame, the same way RuneLite's Screenshot plugin
		// captures one. Encoding happens off the draw thread.
		drawManager.requestNextFrameListener(image ->
		{
			BufferedImage screenshot = ImageUtil.bufferedImageFromImage(image);
			executor.execute(() -> markPaid(payoutId, recipientRsn, prize, encodeScreenshotForUpload(screenshot)));
		});
	}

	private void markPaid(String payoutId, String recipientRsn, String prize, @Nullable byte[] screenshotJpeg)
	{
		apiClient.markPayoutPaid(payoutId, screenshotJpeg, r ->
		{
			if (r.ok() && r.body.paid)
			{
				notifier.notify(brand() + ": marked " + prize + " paid to " + recipientRsn
					+ (r.body.screenshotUploaded ? " (screenshot attached)." : " (no screenshot attached)."));
				SwingUtilities.invokeLater(() -> panel.removeAdminPayout(payoutId));
				poll();
			}
			else if (r.body != null && r.body.needsScreenshot && !config.attachPayoutScreenshot())
			{
				notifier.notify(brand() + ": the site requires a payment screenshot. Turn on \"Staff: attach payout screenshot\" in the plugin settings and try again.");
			}
			else
			{
				notifier.notify(brand() + ": couldn't mark as paid -- " + r.errorMessage());
			}
		});
	}

	@Override
	public void onIngameEventsRequested()
	{
		apiClient.fetchIngameEvents(r ->
		{
			List<IngameEvent> events = r.ok() && r.body.events != null ? r.body.events : java.util.Collections.emptyList();
			if (!r.ok())
			{
				notifier.notify(brand() + ": couldn't load in-game events -- " + r.errorMessage());
			}
			// Widgets are read on the client thread: if the Clan Events list
			// is open, it refines each event's "already added" flag.
			clientThread.invoke(() ->
			{
				List<InGameEventsReader.InGameEventRow> liveRows = ingameEventsReader.readOpenList();
				if (liveRows != null)
				{
					for (IngameEvent event : events)
					{
						if (!event.addedIngame && InGameEventsReader.isPresentIn(event, liveRows))
						{
							event.addedIngame = true;
						}
					}
				}
				SwingUtilities.invokeLater(() -> panel.setIngameEvents(events));
			});
		});
	}

	@Override
	public void onStartGuideRequested(IngameEvent event)
	{
		activeGuide = new IngameEventGuide(event);
		guideOverlay.setGuide(activeGuide);
		// Check where the admin actually is right now rather than assuming
		// nothing's open -- if they had the events list (or even the create
		// form) open before clicking Start Guide, skip straight past the
		// steps that are already done.
		clientThread.invoke(() -> {
			syncGuidePhaseToLiveState();
			SwingUtilities.invokeLater(() -> panel.setGuideStep(guideStep(activeGuide)));
		});
	}

	@Override
	public void onGuideNextRequested()
	{
		if (activeGuide != null)
		{
			advanceGuide();
		}
	}

	@Override
	public void onGuideBackRequested()
	{
		if (activeGuide != null)
		{
			activeGuide.regress();
			SwingUtilities.invokeLater(() -> panel.setGuideStep(guideStep(activeGuide)));
		}
	}

	@Override
	public void onGuideCancelRequested()
	{
		activeGuide = null;
		guideOverlay.setGuide(null);
		SwingUtilities.invokeLater(() -> panel.setGuideStep(null));
	}

	@Override
	public void onSaveClanSettingsRequested(String clanName, Theme theme)
	{
		apiClient.saveClanSettings(clanName, theme.key, r ->
		{
			if (r.ok() && r.body.saved)
			{
				notifier.notify(clanName + ": plugin settings saved. Every member's plugin picks them up on its next refresh.");
				poll();
			}
			else
			{
				notifier.notify(brand() + ": couldn't save clan settings -- " + r.errorMessage());
			}
		});
	}

	private void confirmIngameEventAdded(String eventId)
	{
		apiClient.markIngameEventAdded(eventId, r ->
		{
			if (r.ok() && r.body.marked)
			{
				notifier.notify(brand() + ": marked as created in-game.");
			}
			else
			{
				notifier.notify(brand() + ": created in-game, but couldn't update the site (" + r.errorMessage() + "). Mark it on the site's in-game events page.");
			}
			onIngameEventsRequested();
		});
	}

	// ---------------------------------------------------------------------
	// Linking: the member approves a code on the site, and the first
	// successful poll hands this client its token, stored as a secret config.
	// ---------------------------------------------------------------------

	/**
	 * Generates a private client secret, asks the site for a one-time code
	 * bound to that secret's hash, opens the approval page, then polls until
	 * the member approves. The secret is what stops anyone who merely saw the
	 * code from claiming the token.
	 */
	@Override
	public void onLinkClientRequested()
	{
		cancelLink();
		HttpUrl site = apiClient.site();
		if (site == null)
		{
			SwingUtilities.invokeLater(() -> panel.setLinkStatus("Enter your Clan website URL in this plugin's settings first (wrench icon)."));
			return;
		}
		String clientSecret = UUID.randomUUID().toString() + UUID.randomUUID().toString();
		SwingUtilities.invokeLater(() -> panel.setLinkStatus("Contacting " + site.host() + "..."));

		apiClient.startLink(site, clientSecret, r ->
		{
			LinkStartResponse start = r.body;
			if (!r.ok() || start.code == null || start.linkUrl == null)
			{
				String reason = r.errorMessage();
				SwingUtilities.invokeLater(() -> panel.setLinkStatus("Linking failed: " + reason));
				return;
			}

			String code = start.code;
			String linkUrl = start.linkUrl;
			// Short lines with the code on its own line: the sidebar is narrow.
			SwingUtilities.invokeLater(() ->
			{
				LinkBrowser.browse(linkUrl);
				panel.setLinkStatus("Approve this client in your\nbrowser. If no tab opened, go to\n" + linkUrl + "\nCheck the code matches:");
				panel.setLinkCode(code);
			});

			synchronized (this)
			{
				linkTask = executor.scheduleWithFixedDelay(() -> pollLinkOnce(site, code, clientSecret), LINK_POLL_SECONDS, LINK_POLL_SECONDS, TimeUnit.SECONDS);
				linkTimeout = executor.schedule(() ->
				{
					cancelLink();
					SwingUtilities.invokeLater(() -> panel.setLinkStatus("That code expired before it was approved. Try again."));
				}, LINK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
			}
		});
	}

	private void pollLinkOnce(HttpUrl site, String code, String clientSecret)
	{
		apiClient.pollLink(site, code, clientSecret, r ->
		{
			LinkPollResponse poll = r.body;
			if (poll == null || poll.status == null)
			{
				// Unreachable, rate limited (429) or a server error: keep
				// polling until the code expires.
				return;
			}

			switch (poll.status)
			{
				case "pending":
					return;
				case "approved":
					cancelLink();
					if (poll.token != null && !poll.token.isEmpty())
					{
						// Record which site issued the token first: the token is only
						// ever sent there. Setting the key then triggers onConfigChanged,
						// which starts polling the digest.
						configManager.setConfiguration(CONFIG_GROUP, "linkedSite", ClanSiteApiClient.origin(site));
						configManager.setConfiguration(CONFIG_GROUP, "apiKey", poll.token);
						SwingUtilities.invokeLater(() -> panel.setLinkStatus(null));
						notifier.notify(brand() + ": this client is now linked to your account.");
					}
					else
					{
						SwingUtilities.invokeLater(() -> panel.setLinkStatus("Linking failed: the site approved but sent no key. Try again."));
					}
					return;
				case "expired":
					cancelLink();
					SwingUtilities.invokeLater(() -> panel.setLinkStatus("That code expired before it was approved. Try again."));
					return;
				case "consumed":
					cancelLink();
					SwingUtilities.invokeLater(() -> panel.setLinkStatus("That code was already used. Try again."));
					return;
				default: // invalid
					cancelLink();
					SwingUtilities.invokeLater(() -> panel.setLinkStatus("Linking failed: the code is no longer valid. Try again."));
			}
		});
	}

	@Override
	public void onCancelLinkRequested()
	{
		cancelLink();
		SwingUtilities.invokeLater(() -> panel.setLinkStatus(null));
	}

	private synchronized void cancelLink()
	{
		if (linkTask != null)
		{
			linkTask.cancel(false);
			linkTask = null;
		}
		if (linkTimeout != null)
		{
			linkTimeout.cancel(false);
			linkTimeout = null;
		}
	}

	private void advanceGuide()
	{
		activeGuide.advance();
		SwingUtilities.invokeLater(() -> panel.setGuideStep(guideStep(activeGuide)));
	}

	// Vercel caps request bodies well below what a full-resolution PNG game
	// screenshot can reach, so payout proof is sent as JPEG, capped in width.
	private static final int MAX_SCREENSHOT_WIDTH = 1920;

	@Nullable
	private static byte[] encodeScreenshotForUpload(BufferedImage screenshot)
	{
		try
		{
			BufferedImage toEncode = screenshot;
			if (screenshot.getWidth() > MAX_SCREENSHOT_WIDTH)
			{
				int targetHeight = Math.round(screenshot.getHeight() * (MAX_SCREENSHOT_WIDTH / (float) screenshot.getWidth()));
				toEncode = ImageUtil.resizeImage(screenshot, MAX_SCREENSHOT_WIDTH, targetHeight);
			}

			// JPEG has no alpha channel: flatten onto an opaque canvas first.
			BufferedImage rgb = new BufferedImage(toEncode.getWidth(), toEncode.getHeight(), BufferedImage.TYPE_INT_RGB);
			Graphics2D g = rgb.createGraphics();
			g.drawImage(toEncode, 0, 0, null);
			g.dispose();

			ByteArrayOutputStream out = new ByteArrayOutputStream();
			ImageIO.write(rgb, "jpg", out);
			return out.toByteArray();
		}
		catch (IOException e)
		{
			// Non-fatal: the site treats a missing screenshot as best-effort
			// unless it requires one, in which case it says so.
			log.warn("Failed to encode payout screenshot, marking paid without one", e);
			return null;
		}
	}

	// ---------------------------------------------------------------------
	// The digest
	// ---------------------------------------------------------------------

	/** Asynchronous; safe to call from any thread. Does nothing until this client is linked. */
	private void poll()
	{
		if (!apiClient.isLinked())
		{
			return;
		}
		apiClient.fetchReminders(r ->
		{
			if (r.status == 401)
			{
				handleUnauthorized();
			}
			else if (r.ok())
			{
				handleReminders(r.body);
			}
			else
			{
				log.debug("Clan site digest unavailable: {}", r.errorMessage());
			}
		});
	}

	/**
	 * The site no longer accepts this client's token (revoked from the
	 * site's Linked Clients list). Nothing will work with it again, so drop
	 * it and show the Link card. Clearing the key also stops later polls.
	 */
	private void handleUnauthorized()
	{
		if (!apiClient.isLinked())
		{
			return;
		}
		configManager.setConfiguration(CONFIG_GROUP, "apiKey", "");
		configManager.setConfiguration(CONFIG_GROUP, "linkedSite", "");
		SwingUtilities.invokeLater(panel::resetForRelink);
		notifier.notify(brand() + ": this client was unlinked on the site. Link it again from the panel.");
	}

	private synchronized void handleReminders(RemindersResponse reminders)
	{
		// Branding first, so every notification below and the panel render
		// use the clan's own name and theme.
		if (reminders.branding != null)
		{
			branding = reminders.branding;
			guideOverlay.setTheme(Theme.fromKey(reminders.branding.theme));
		}

		List<RemindersResponse.EventReminder> events = reminders.events;
		if (events != null && config.notifyEvents())
		{
			for (RemindersResponse.EventReminder event : events)
			{
				if (event.id != null && notifiedEventIds.add(event.id))
				{
					notifier.notify(brand() + ": upcoming event \"" + event.title + "\"");
				}
			}
		}

		List<RemindersResponse.Announcement> announcements = reminders.announcements;
		if (announcements != null)
		{
			for (RemindersResponse.Announcement a : announcements)
			{
				if (a.id != null && notifiedAnnouncementIds.add(a.id) && announcementsSeeded && config.notifyAnnouncements())
				{
					notifier.notify(brand() + ": new announcement -- " + a.title);
				}
			}
			announcementsSeeded = true;
		}

		List<RemindersResponse.PendingPrize> prizes = reminders.myPendingPrizes;
		if (prizes != null && config.notifyPrizes())
		{
			for (RemindersResponse.PendingPrize prize : prizes)
			{
				String key = prize.competition + "|" + prize.prize;
				if (notifiedPrizeKeys.add(key))
				{
					notifier.notify(brand() + ": you have a pending prize -- " + prize.prize + " (" + prize.competition + ")");
				}
			}
		}

		RemindersResponse.AdminDigest admin = reminders.admin;
		if (admin != null && config.notifyAdmin())
		{
			String signature = admin.unpaidPayoutsCount + ":" + admin.pendingGnomieReviews + ":" + admin.pendingTestimonials;
			boolean hasBacklog = admin.unpaidPayoutsCount > 0 || admin.pendingGnomieReviews > 0 || admin.pendingTestimonials > 0;
			if (hasBacklog && !Objects.equals(signature, lastAdminSignature))
			{
				notifier.notify(String.format(
					"%s admin backlog: %d unpaid payouts, %d gnomie reviews, %d testimonials",
					brand(), admin.unpaidPayoutsCount, admin.pendingGnomieReviews, admin.pendingTestimonials
				));
			}
			lastAdminSignature = signature;
		}

		SwingUtilities.invokeLater(() ->
		{
			panel.applyBranding(reminders.branding);
			panel.update(reminders);
		});
	}

	/**
	 * The panel's stepper view of the active guide: three lead-in steps
	 * (open the panel, Edit Mode, Create), one per form field, then the
	 * final Create -- so "step 5 of 12" means the same on the progress bar
	 * as it does in the overlay.
	 */
	private ClanCompanionPanel.GuideStep guideStep(IngameEventGuide guide)
	{
		int total = 3 + IngameEventGuideField.values().length + 1;
		switch (guide.phase)
		{
			case OPEN_PANEL:
				return new ClanCompanionPanel.GuideStep(1, total, "Open Clan Events",
					"Open your Clan tab in-game, then Settings → Events.", null);
			case EDIT_MODE:
				return new ClanCompanionPanel.GuideStep(2, total, "Turn on Edit Mode",
					"Click Edit Mode under the events list. Moves on by itself once it's on.", null);
			case CLICK_CREATE:
				return new ClanCompanionPanel.GuideStep(3, total, "Start a new event",
					"Click Create. The form opens and the guide walks each field.", null);
			case FINAL_CREATE:
				return new ClanCompanionPanel.GuideStep(total, total, "Create it",
					"Every field's set -- click Create in-game to finish. Detected automatically once it's created.", null);
			case FIELDS:
			default:
				IngameEventGuideField field = guide.currentField();
				String target = field.targetValue(guide.event);
				boolean hasTarget = target != null && !target.trim().isEmpty();
				String instruction;
				if (field.isDropdown())
				{
					instruction = hasTarget
						? "Open the " + field.label + " dropdown and pick"
						: "Open the " + field.label + " dropdown -- the site set no value, choose what fits.";
				}
				else
				{
					instruction = hasTarget
						? "Set " + field.label + " to"
						: "Set " + field.label + " -- the site set no value.";
				}
				return new ClanCompanionPanel.GuideStep(4 + guide.fieldIndex, total, "Set " + field.label, instruction, hasTarget ? target : null);
		}
	}
}
