package com.clancompanion.plugin;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GradientPaint;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.util.LinkBrowser;
import okhttp3.HttpUrl;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;

/**
 * Sidebar panel, laid out as a two-tier tabbed shell:
 *
 * <pre>
 *   header card (clan name, refresh, RSN + points, linked dot)
 *   [ Member | Admin ]            tier 1 -- Admin only renders with permission
 *   Home · Events · Standings     tier 2 -- one underline-tab row per tier
 *   ---- scrolling page ----
 *   [ Open <your site> ]          pinned footer
 * </pre>
 *
 * Every tab is a {@link Page}: a title, a visibility rule, an optional
 * lazy-load hook, and a build method that fills the page column. Adding a
 * feature later means adding one Page to {@link #memberPages} or
 * {@link #adminPages}; the tab rows, gating and navigation come for free.
 *
 * Unwrapped ({@code super(false)}) so this panel owns the whole sidebar
 * column: the header, tab rows and footer stay put while only the page
 * scrolls, which RuneLite's own wrapper (one scroll pane around everything)
 * can't do.
 */
@Slf4j
public class ClanCompanionPanel extends PluginPanel
{
	// ---- palette: the clan's Theme (owner-chosen, served by the site) plus a few fixed greys ----
	private Theme theme = Theme.MOSS;
	private Color accent = theme.headerAccent;
	private Color prizeColor = theme.prize;
	private Color backlogColor = theme.backlogNonZero;
	private Color tint = mix(theme.headerEnd, ColorScheme.DARK_GRAY_COLOR, 0.30f);
	// Every card's headline -- event title, announcement title, competition
	// name, prize, payout recipient -- shares this one colour so sections
	// look uniform. Body text stays white/grey; values keep the prize colour.
	private Color cardTitle = theme.headerAccent;
	private static final Color CARD_BACKGROUND = Theme.CARD_BACKGROUND;
	private static final Color NOT_SIGNED_UP_COLOR = Theme.MUTED;
	private static final Color BACKLOG_ZERO_COLOR = Theme.BACKLOG_ZERO;
	private static final Color TAB_IDLE = new Color(0x2f, 0x2f, 0x2f);
	private static final Color TAB_ACTIVE = new Color(0x4b, 0x4b, 0x4b);
	private static final Color TAB_BORDER = new Color(0x4a, 0x4a, 0x4a);
	private static final Color UNDERLINE_IDLE = new Color(0x3a, 0x3a, 0x3a);
	private static final Color LINKED_DOT = new Color(0x7e, 0xd9, 0x57);
	private static final int CARD_RADIUS = 8;

	// ---- geometry, derived from RuneLite's sidebar rather than guessed ----
	// An unwrapped panel is handed the whole sidebar column: PANEL_WIDTH plus
	// the strip RuneLite would otherwise spend on its own scrollbar.
	private static final int OUTER_WIDTH = PluginPanel.PANEL_WIDTH + PluginPanel.SCROLLBAR_WIDTH;          // 242
	private static final int SHELL_WIDTH = OUTER_WIDTH - 2 * PluginPanel.BORDER_OFFSET;                    // 230: header, tabs, footer
	private static final int PAGE_PADDING = 4;
	private static final int CARD_PADDING = 10;
	// A page column with the scrollbar showing. When it isn't, cards simply
	// stretch a little wider and text wraps a touch early -- never clips.
	private static final int PAGE_WIDTH = SHELL_WIDTH - PluginPanel.SCROLLBAR_WIDTH - 2 * PAGE_PADDING;    // 205
	private static final int CARD_TEXT_WIDTH = PAGE_WIDTH - 2 * CARD_PADDING;                              // 185
	private static final int EVENT_TEXT_WIDTH = CARD_TEXT_WIDTH - 16;                                      // status dot + strut
	private static final int HEADER_TEXT_WIDTH = SHELL_WIDTH - 2 * 12 - 28;                                // header pads 12, refresh button 28
	private static final int LABEL_COLUMN_WIDTH = 62;

	private static final DateTimeFormatter EVENT_TIME_FORMAT = DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a");

	/** The clan's name as served by the site. Neutral until the first poll. */
	private String clanName = "Clan Web Companion";
	private RemindersResponse.Branding branding;

	/** Fired when the member clicks Check In / Remove Check-In on an expanded event card. */
	interface CheckInListener
	{
		void onCheckInRequested(String eventId, String code);
		void onRemoveCheckInRequested(String eventId);
	}

	/** Fired from the Admin tier (manage_payouts/manage_events holders only, enforced server-side). */
	interface AdminListener
	{
		void onAdminPayoutsRequested();
		void onMarkPaidRequested(String payoutId, String recipientRsn, String prize);
		void onIngameEventsRequested();
		void onStartGuideRequested(IngameEvent event);
		void onGuideNextRequested();
		void onGuideBackRequested();
		void onGuideCancelRequested();
		/** Owner-only clan setup (manage_plugin_settings, enforced server-side): the name + theme every member's plugin uses. */
		void onSaveClanSettingsRequested(String clanName, Theme theme);
	}

	/** Fired from the first-run link card: pair this client to the member's site account without a hand-copied key. */
	interface LinkListener
	{
		void onLinkClientRequested();
		void onCancelLinkRequested();
	}

	/**
	 * One step of the in-game creation guide as the panel's stepper shows it.
	 * Built by the plugin from the live {@link IngameEventGuide} so the
	 * progress bar, step counter and overlay all agree on "step 5 of 12".
	 */
	static final class GuideStep
	{
		final int index;
		final int total;
		final String title;
		final String instruction;
		/** The value to enter, shown in the prize colour after the instruction; null when the site set none. */
		final String target;

		GuideStep(int index, int total, String title, String instruction, String target)
		{
			this.index = index;
			this.total = total;
			this.title = title;
			this.instruction = instruction;
			this.target = target;
		}
	}

	// ---- shell ----
	private enum Tier
	{
		MEMBER("Member"),
		ADMIN("Admin");

		final String label;

		Tier(String label)
		{
			this.label = label;
		}
	}

	/** A tab. Build into the page column; the shell handles the rest. */
	private abstract class Page
	{
		final String title;

		Page(String title)
		{
			this.title = title;
		}

		boolean visible()
		{
			return true;
		}

		/** Called each time the page is rendered -- the place to kick off a lazy fetch. */
		void onShown()
		{
		}

		abstract void build(JPanel column);
	}

	private final JPanel top = new JPanel();
	private final ScrollColumn page = new ScrollColumn();
	private final JScrollPane scroll;
	private final JPanel footer = new JPanel();
	private final List<Page> memberPages = new ArrayList<>();
	private final List<Page> adminPages = new ArrayList<>();
	private final Page ingamePage;
	private final Page settingsPage;
	private Tier activeTier = Tier.MEMBER;
	private final Map<Tier, Integer> activeTab = new EnumMap<>(Tier.class);

	private final CheckInListener checkInListener;
	private final AdminListener adminListener;
	private final LinkListener linkListener;
	private final Runnable refreshListener;
	private final ClanCompanionConfig config;

	// ---- state that must survive a rebuild (every setter re-renders from scratch) ----
	private RemindersResponse lastReminders;
	private String linkStatus;
	private String linkCode;
	private final Set<String> expandedEventIds = new HashSet<>();
	private boolean payoutsExpanded;
	private boolean adminPayoutsLoading;
	private List<AdminPayout> adminPayouts;
	private boolean ingameEventsLoading;
	private List<IngameEvent> ingameEvents;
	private GuideStep guideStep;
	private IngameEvent guidedEvent;
	private Theme settingsTheme;

	public ClanCompanionPanel(ClanCompanionConfig config, CheckInListener checkInListener, AdminListener adminListener, LinkListener linkListener, Runnable refreshListener)
	{
		super(false);
		this.config = config;
		this.linkListener = linkListener;
		this.checkInListener = checkInListener;
		this.adminListener = adminListener;
		this.refreshListener = refreshListener;

		setLayout(new BorderLayout(0, 6));
		setBorder(BorderFactory.createEmptyBorder(BORDER_OFFSET, BORDER_OFFSET, BORDER_OFFSET, BORDER_OFFSET));
		setBackground(ColorScheme.DARK_GRAY_COLOR);
		setPreferredSize(new Dimension(OUTER_WIDTH, 0));

		top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
		top.setBackground(ColorScheme.DARK_GRAY_COLOR);

		page.setLayout(new BoxLayout(page, BoxLayout.Y_AXIS));
		page.setBackground(ColorScheme.DARK_GRAY_COLOR);
		page.setBorder(BorderFactory.createEmptyBorder(PAGE_PADDING, PAGE_PADDING, PAGE_PADDING, PAGE_PADDING));

		scroll = new JScrollPane(page);
		scroll.setBorder(null);
		scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
		scroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
		scroll.getVerticalScrollBar().setPreferredSize(new Dimension(PluginPanel.SCROLLBAR_WIDTH, 0));
		scroll.getVerticalScrollBar().setUnitIncrement(16);
		scroll.setBackground(ColorScheme.DARK_GRAY_COLOR);
		scroll.getViewport().setBackground(ColorScheme.DARK_GRAY_COLOR);

		footer.setLayout(new BoxLayout(footer, BoxLayout.Y_AXIS));
		footer.setBackground(ColorScheme.DARK_GRAY_COLOR);

		add(top, BorderLayout.NORTH);
		add(scroll, BorderLayout.CENTER);
		add(footer, BorderLayout.SOUTH);

		// The tab registry. Order here is tab order.
		memberPages.add(new HomePage());
		memberPages.add(new EventsPage());
		memberPages.add(new StandingsPage());
		adminPages.add(new BacklogPage());
		ingamePage = new IngamePage();
		adminPages.add(ingamePage);
		settingsPage = new SettingsPage();
		adminPages.add(settingsPage);

		render();
	}

	// =====================================================================
	// Public surface used by the plugin
	// =====================================================================

	/** Updates (or clears, if null -- which also clears the code) the pairing progress shown on the link card. Lines split on \n. */
	void setLinkStatus(String status)
	{
		linkStatus = status;
		if (status == null)
		{
			linkCode = null;
		}
		if (lastReminders == null)
		{
			render();
		}
	}

	void setLinkCode(String code)
	{
		linkCode = code;
		if (lastReminders == null)
		{
			render();
		}
	}

	/**
	 * Re-reads the plugin config (the linked key) and redraws. Called when the
	 * settings dialog changes anything, so clearing the key shows the Link
	 * card straight away.
	 */
	void refreshFromConfig()
	{
		render();
	}

	/** Back to the pre-link state after the site rejected the stored key (revoked from the Account page). */
	void resetForRelink()
	{
		lastReminders = null;
		linkStatus = null;
		linkCode = null;
		render();
	}

	/** Applies the clan-wide branding the site served (name + theme) before a render. Null-safe. */
	void applyBranding(RemindersResponse.Branding served)
	{
		if (served == null)
		{
			return;
		}
		branding = served;
		if (served.clanName != null && !served.clanName.trim().isEmpty())
		{
			clanName = served.clanName.trim();
		}
		theme = Theme.fromKey(served.theme);
		accent = theme.headerAccent;
		prizeColor = theme.prize;
		backlogColor = theme.backlogNonZero;
		tint = mix(theme.headerEnd, ColorScheme.DARK_GRAY_COLOR, 0.30f);
		cardTitle = theme.headerAccent;
	}

	void update(RemindersResponse reminders)
	{
		lastReminders = reminders;
		render();
	}

	/** Called back once the admin payouts list has been fetched (or failed -- pass an empty list). */
	void setAdminPayouts(List<AdminPayout> payouts)
	{
		adminPayoutsLoading = false;
		adminPayouts = payouts;
		render();
	}

	/** Drops one payout from the cached list right after a successful Mark Paid, ahead of the next poll. */
	void removeAdminPayout(String payoutId)
	{
		if (adminPayouts == null)
		{
			return;
		}
		adminPayouts.removeIf(p -> p.id.equals(payoutId));
		render();
	}

	/** Called back once the in-game events backlog has been fetched (or failed -- pass an empty list). */
	void setIngameEvents(List<IngameEvent> events)
	{
		ingameEventsLoading = false;
		ingameEvents = events;
		render();
	}

	/**
	 * Shows (or clears, if null) the active guide's current step. A live
	 * guide pulls the panel onto the Admin › In-game tab so the stepper is
	 * on screen without the admin hunting for it.
	 */
	void setGuideStep(GuideStep step)
	{
		guideStep = step;
		if (step == null)
		{
			guidedEvent = null;
		}
		else
		{
			activeTier = Tier.ADMIN;
			activeTab.put(Tier.ADMIN, adminPages.indexOf(ingamePage));
		}
		render();
	}

	// =====================================================================
	// Shell
	// =====================================================================

	private void render()
	{
		top.removeAll();
		page.removeAll();
		footer.removeAll();

		boolean missingUrl = siteUrl().isEmpty();
		boolean missingKey = !hasTokenForSite();
		boolean linked = !missingUrl && !missingKey && lastReminders != null;

		top.add(headerCard(linked));

		if (missingUrl)
		{
			page.add(setupCard());
		}
		else if (missingKey)
		{
			page.add(linkCard());
		}
		else if (lastReminders == null)
		{
			page.add(wrappedMuted("Linked -- waiting for the first check-in with the site...", PAGE_WIDTH));
		}
		else
		{
			boolean adminAvailable = !visiblePages(Tier.ADMIN).isEmpty();
			if (!adminAvailable)
			{
				activeTier = Tier.MEMBER;
			}
			top.add(verticalGap(6));
			if (adminAvailable)
			{
				top.add(tierTabs());
				top.add(verticalGap(4));
			}
			List<Page> pages = visiblePages(activeTier);
			if (pages.isEmpty())
			{
				// Every tab on this tier revoked for this rank (or no rank at
				// all): say so instead of drawing an empty tab row.
				page.add(promptCard("Nothing to show yet",
					"Your rank doesn't have access to any plugin tabs. Tab access is managed on the site's Permissions page -- ask a staff member.", null));
			}
			else
			{
				int index = Math.max(0, Math.min(activeTab.getOrDefault(activeTier, 0), pages.size() - 1));
				top.add(pageTabs(pages, index));
				Page current = pages.get(index);
				current.onShown();
				current.build(page);
			}
		}

		if (siteLinkAllowed())
		{
			footer.add(siteButton());
		}

		top.revalidate();
		page.revalidate();
		footer.revalidate();
		revalidate();
		repaint();
	}

	private List<Page> visiblePages(Tier tier)
	{
		List<Page> source = tier == Tier.MEMBER ? memberPages : adminPages;
		return source.stream().filter(Page::visible).collect(Collectors.toList());
	}

	/** The site's per-rank tab grants, or null when the site predates them (treated as "show everything"). */
	private RemindersResponse.Tabs tabs()
	{
		return lastReminders != null ? lastReminders.tabs : null;
	}

	/**
	 * Only a linked client whose account the site resolved to a clan rank
	 * gets pointed at the clan's website -- the header title and footer
	 * button are plain for anyone else, so the plugin never advertises a
	 * clan to someone who isn't in it.
	 */
	private boolean siteLinkAllowed()
	{
		return lastReminders != null
			&& lastReminders.member != null
			&& lastReminders.member.clanRank != null
			&& !lastReminders.member.clanRank.trim().isEmpty()
			&& !siteUrl().isEmpty();
	}

	private void selectTier(Tier tier)
	{
		activeTier = tier;
		scrollToTop();
		render();
	}

	private void selectTab(Tier tier, int index)
	{
		activeTier = tier;
		activeTab.put(tier, index);
		scrollToTop();
		render();
	}

	private void showPage(Page target)
	{
		Tier tier = memberPages.contains(target) ? Tier.MEMBER : Tier.ADMIN;
		selectTab(tier, visiblePages(tier).indexOf(target));
	}

	private void scrollToTop()
	{
		SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(0));
	}

	private JPanel headerCard(boolean linked)
	{
		RoundedPanel card = new RoundedPanel(theme.headerStart, theme.headerEnd, CARD_RADIUS);
		card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
		card.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
		card.setAlignmentX(Component.LEFT_ALIGNMENT);

		JLabel title = wrappedBold(clanName.toUpperCase(), accent, HEADER_TEXT_WIDTH);
		if (siteLinkAllowed())
		{
			title.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
			title.setToolTipText("Open " + siteUrl());
			title.addMouseListener(new MouseAdapter()
			{
				@Override
				public void mouseClicked(MouseEvent e)
				{
					openSite();
				}
			});
		}

		JPanel titleRow = new JPanel();
		titleRow.setLayout(new BoxLayout(titleRow, BoxLayout.X_AXIS));
		titleRow.setOpaque(false);
		titleRow.setAlignmentX(Component.LEFT_ALIGNMENT);
		titleRow.add(title);
		titleRow.add(Box.createHorizontalGlue());
		titleRow.add(refreshButton());
		card.add(titleRow);

		String subtitleHtml;
		if (linked && lastReminders.member != null)
		{
			String rsn = lastReminders.member.rsn != null ? lastReminders.member.rsn : "Linked";
			subtitleHtml = String.format("<span style='color:#%s;'>&#9679;</span> %s &nbsp; <span style='color:#%s; font-weight:bold;'>%,d pts</span>",
				hex(LINKED_DOT), escapeHtml(rsn), hex(prizeColor), lastReminders.member.points);
		}
		else if (linked)
		{
			subtitleHtml = String.format("<span style='color:#%s;'>&#9679;</span> Linked", hex(LINKED_DOT));
		}
		else
		{
			subtitleHtml = String.format("<span style='color:#%s;'>&#9679;</span> Not linked yet", hex(Theme.MUTED));
		}
		card.add(wrappedHtmlLabel(subtitleHtml, Color.WHITE, FontManager.getRunescapeSmallFont(), HEADER_TEXT_WIDTH + 28));
		return card;
	}

	/** Tier 1: a segmented Member | Admin control. Only rendered when Admin has something to show. */
	private JPanel tierTabs()
	{
		JPanel row = new JPanel(new GridLayout(1, Tier.values().length, 3, 0));
		row.setOpaque(false);
		row.setAlignmentX(Component.LEFT_ALIGNMENT);
		for (Tier tier : Tier.values())
		{
			boolean active = tier == activeTier;
			String text = tier.label;
			if (tier == Tier.ADMIN)
			{
				int backlog = adminBacklogTotal();
				if (backlog > 0)
				{
					text += " (" + backlog + ")";
				}
			}
			JLabel cell = new JLabel(text, SwingConstants.CENTER);
			cell.setOpaque(true);
			cell.setBackground(active ? TAB_ACTIVE : TAB_IDLE);
			cell.setForeground(active ? Color.WHITE : ColorScheme.LIGHT_GRAY_COLOR);
			cell.setFont(FontManager.getRunescapeSmallFont());
			cell.setBorder(BorderFactory.createCompoundBorder(
				BorderFactory.createLineBorder(active ? new Color(0x66, 0x66, 0x66) : TAB_BORDER),
				BorderFactory.createEmptyBorder(4, 2, 4, 2)));
			cell.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
			cell.addMouseListener(new MouseAdapter()
			{
				@Override
				public void mouseClicked(MouseEvent e)
				{
					selectTier(tier);
				}
			});
			row.add(cell);
		}
		capHeight(row);
		return row;
	}

	/** Tier 2: underline tabs, one per visible page of the active tier. */
	private JPanel pageTabs(List<Page> pages, int activeIndex)
	{
		JPanel row = new JPanel(new GridLayout(1, pages.size(), 0, 0));
		row.setOpaque(false);
		row.setAlignmentX(Component.LEFT_ALIGNMENT);
		for (int i = 0; i < pages.size(); i++)
		{
			final int index = i;
			boolean active = i == activeIndex;
			JLabel cell = new JLabel(pages.get(i).title, SwingConstants.CENTER);
			cell.setForeground(active ? Color.WHITE : ColorScheme.LIGHT_GRAY_COLOR);
			cell.setFont(active ? FontManager.getRunescapeBoldFont() : FontManager.getRunescapeSmallFont());
			cell.setBorder(BorderFactory.createCompoundBorder(
				BorderFactory.createMatteBorder(0, 0, 2, 0, active ? accent : UNDERLINE_IDLE),
				BorderFactory.createEmptyBorder(5, 2, 4, 2)));
			cell.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
			cell.addMouseListener(new MouseAdapter()
			{
				@Override
				public void mouseClicked(MouseEvent e)
				{
					selectTab(activeTier, index);
				}
			});
			row.add(cell);
		}
		capHeight(row);
		return row;
	}

	private JButton siteButton()
	{
		String host = siteUrl().replaceFirst("^https?://", "").replaceFirst("/.*$", "");
		JButton button = new JButton("Open " + host);
		button.setFocusPainted(false);
		button.setAlignmentX(Component.LEFT_ALIGNMENT);
		button.setMaximumSize(new Dimension(Integer.MAX_VALUE, button.getPreferredSize().height));
		button.setToolTipText(siteUrl());
		button.addActionListener(e -> openSite());
		return button;
	}

	private JButton refreshButton()
	{
		JButton button = new JButton("⟳");
		button.setForeground(accent);
		button.setFont(FontManager.getRunescapeBoldFont());
		button.setToolTipText("Refresh now");
		button.setFocusPainted(false);
		button.setContentAreaFilled(false);
		button.setBorderPainted(false);
		button.setMargin(new Insets(0, 4, 0, 0));
		button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		button.addActionListener(e -> {
			refreshListener.run();
			// Anything already fetched on demand refreshes too -- otherwise a
			// manual refresh would leave those lists stale while the rest
			// of the panel updated.
			if (adminPayouts != null)
			{
				adminPayoutsLoading = true;
				adminListener.onAdminPayoutsRequested();
			}
			if (ingameEvents != null)
			{
				ingameEventsLoading = true;
				adminListener.onIngameEventsRequested();
			}
			render();
		});
		return button;
	}

	// =====================================================================
	// Pre-link pages (no tabs)
	// =====================================================================

	private JPanel setupCard()
	{
		RoundedPanel card = baseCard();
		card.add(boldLabel("Set up", cardTitle));
		card.add(verticalGap(4));
		card.add(wrappedMuted("Open this plugin's settings (wrench icon) and enter your clan website's address under Clan website URL. Your clan's staff can tell you what it is.", CARD_TEXT_WIDTH));
		card.add(verticalGap(8));
		// The config-change event normally redraws this on its own; the
		// button is the belt to that suspenders, and an obvious next step.
		JButton check = fullWidthButton("I've entered it -- check again");
		check.setToolTipText("Re-read the plugin settings");
		check.addActionListener(e -> render());
		card.add(check);
		return card;
	}

	private JPanel linkCard()
	{
		RoundedPanel card = baseCard();
		card.add(wrappedBold("Connect to " + clanName, cardTitle, CARD_TEXT_WIDTH));
		card.add(verticalGap(4));

		if (linkStatus != null)
		{
			for (String line : linkStatus.split("\n"))
			{
				card.add(wrappedMuted(line, CARD_TEXT_WIDTH));
			}
			if (linkCode != null)
			{
				card.add(verticalGap(8));
				card.add(codeLabel(linkCode));
				card.add(verticalGap(8));
			}
			else
			{
				card.add(verticalGap(6));
			}
			JButton cancel = fullWidthButton("Cancel");
			cancel.addActionListener(e -> linkListener.onCancelLinkRequested());
			card.add(cancel);
		}
		else
		{
			card.add(wrappedMuted("Link this client to your account on your clan website: sign in there and approve. That's it.", CARD_TEXT_WIDTH));
			card.add(verticalGap(6));
			JButton link = fullWidthButton("Link this client");
			link.addActionListener(e -> linkListener.onLinkClientRequested());
			card.add(link);
		}
		return card;
	}

	/** The pairing code: one big, spaced, centred line that can't be mistaken for body text. */
	private JLabel codeLabel(String code)
	{
		JLabel label = new JLabel(code, SwingConstants.CENTER);
		label.setOpaque(true);
		label.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		label.setForeground(Color.WHITE);
		label.setFont(FontManager.getRunescapeBoldFont().deriveFont(20f));
		label.setBorder(BorderFactory.createCompoundBorder(
			BorderFactory.createDashedBorder(ColorScheme.MEDIUM_GRAY_COLOR),
			BorderFactory.createEmptyBorder(8, 4, 8, 4)));
		label.setAlignmentX(Component.LEFT_ALIGNMENT);
		label.setMaximumSize(new Dimension(Integer.MAX_VALUE, label.getPreferredSize().height));
		label.setToolTipText("The same code is shown on the site's approval page");
		return label;
	}

	// =====================================================================
	// Member tier
	// =====================================================================

	private class HomePage extends Page
	{
		HomePage()
		{
			super("Home");
		}

		@Override
		boolean visible()
		{
			RemindersResponse.Tabs t = tabs();
			return t == null || t.home;
		}

		@Override
		void build(JPanel column)
		{
			RemindersResponse r = lastReminders;
			List<RemindersResponse.EventReminder> events = safe(r.events);
			List<RemindersResponse.Announcement> announcements = safe(r.announcements);
			List<RemindersResponse.PendingPrize> prizes = safe(r.myPendingPrizes);

			column.add(statStrip(events));
			column.add(verticalGap(8));

			if (branding != null && branding.canConfigure && !branding.configured)
			{
				column.add(promptCard("Set up your clan", "You're the first one here. Pick the name and colours every member's plugin will use.", () -> showPage(settingsPage)));
				column.add(verticalGap(8));
			}

			column.add(sectionLabel("Up next", -1));
			column.add(verticalGap(6));
			if (events.isEmpty())
			{
				column.add(wrappedMuted("Nothing on the calendar this week.", PAGE_WIDTH));
			}
			else
			{
				column.add(eventCard(events.get(0)));
				if (events.size() > 1)
				{
					column.add(verticalGap(4));
					JLabel more = linkLabel("+" + (events.size() - 1) + " more this week", () -> showPage(memberPages.get(1)));
					// Stretch across the column and sit the text on the right edge.
					more.setHorizontalAlignment(SwingConstants.RIGHT);
					more.setMaximumSize(new Dimension(Integer.MAX_VALUE, more.getPreferredSize().height));
					more.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 2));
					column.add(more);
				}
			}

			column.add(verticalGap(10));
			column.add(sectionLabel("Announcements", announcements.isEmpty() ? -1 : announcements.size()));
			column.add(verticalGap(6));
			if (announcements.isEmpty())
			{
				column.add(wrappedMuted("No announcements right now.", PAGE_WIDTH));
			}
			for (RemindersResponse.Announcement announcement : announcements)
			{
				column.add(announcementCard(announcement));
				column.add(verticalGap(6));
			}

			column.add(verticalGap(4));
			column.add(sectionLabel("Your prizes", prizes.isEmpty() ? -1 : prizes.size()));
			column.add(verticalGap(6));
			if (prizes.isEmpty())
			{
				column.add(wrappedMuted("Nothing pending -- nice.", PAGE_WIDTH));
			}
			for (RemindersResponse.PendingPrize prize : prizes)
			{
				column.add(prizeCard(prize));
				column.add(verticalGap(6));
			}
		}
	}

	private class EventsPage extends Page
	{
		EventsPage()
		{
			super("Events");
		}

		@Override
		boolean visible()
		{
			RemindersResponse.Tabs t = tabs();
			return t == null || t.events;
		}

		@Override
		void build(JPanel column)
		{
			List<RemindersResponse.EventReminder> events = safe(lastReminders.events);
			column.add(sectionLabel("This week", events.size()));
			column.add(verticalGap(6));
			if (events.isEmpty())
			{
				column.add(wrappedMuted("Nothing on the calendar this week.", PAGE_WIDTH));
				return;
			}
			for (RemindersResponse.EventReminder event : events)
			{
				column.add(eventCard(event));
				column.add(verticalGap(6));
			}
			column.add(verticalGap(2));
			column.add(wrappedMuted("Click an event for details and check-in.", PAGE_WIDTH));
		}
	}

	private class StandingsPage extends Page
	{
		StandingsPage()
		{
			super("Standings");
		}

		@Override
		boolean visible()
		{
			RemindersResponse.Tabs t = tabs();
			return t == null || t.standings;
		}

		@Override
		void build(JPanel column)
		{
			List<RemindersResponse.Competition> competitions = safe(lastReminders.competitions);
			if (competitions.isEmpty())
			{
				column.add(sectionLabel("Competitions", -1));
				column.add(verticalGap(6));
				column.add(wrappedMuted("No live competitions right now.", PAGE_WIDTH));
				return;
			}
			for (RemindersResponse.Competition competition : competitions)
			{
				column.add(sectionLabel(competitionHeading(competition), -1));
				column.add(verticalGap(6));
				column.add(competitionCard(competition));
				column.add(verticalGap(10));
			}
		}
	}

	// =====================================================================
	// Admin tier
	// =====================================================================

	private class BacklogPage extends Page
	{
		BacklogPage()
		{
			super("Backlog");
		}

		@Override
		boolean visible()
		{
			// The site only sends the admin digest to ranks granted the tab,
			// so its presence is the grant -- the flag is a belt to that.
			RemindersResponse.Tabs t = tabs();
			return lastReminders != null && lastReminders.admin != null && (t == null || t.backlog);
		}

		@Override
		void build(JPanel column)
		{
			RemindersResponse.AdminDigest admin = lastReminders.admin;
			JPanel grid = new JPanel(new GridLayout(2, 2, 5, 5));
			grid.setOpaque(false);
			grid.setAlignmentX(Component.LEFT_ALIGNMENT);
			grid.add(bucket("Payouts", String.valueOf(admin.unpaidPayoutsCount), admin.unpaidPayoutsCount > 0, payoutsExpanded, () -> {
				payoutsExpanded = !payoutsExpanded;
				if (payoutsExpanded && adminPayouts == null && !adminPayoutsLoading)
				{
					adminPayoutsLoading = true;
					adminListener.onAdminPayoutsRequested();
				}
				render();
			}));
			grid.add(bucket("Reviews", String.valueOf(admin.pendingGnomieReviews), admin.pendingGnomieReviews > 0, false, () -> openSitePath("/admin")));
			grid.add(bucket("Testimonials", String.valueOf(admin.pendingTestimonials), admin.pendingTestimonials > 0, false, () -> openSitePath("/admin")));
			long missing = missingIngameCount();
			grid.add(bucket("In-game", ingameEvents == null ? "–" : String.valueOf(missing), ingameEvents != null && missing > 0, false, () -> showPage(ingamePage)));
			capHeight(grid);
			column.add(grid);

			if (payoutsExpanded)
			{
				column.add(verticalGap(10));
				column.add(sectionLabel("Who needs paying", -1));
				column.add(verticalGap(6));
				if (adminPayoutsLoading)
				{
					column.add(wrappedMuted("Loading...", PAGE_WIDTH));
				}
				else if (safe(adminPayouts).isEmpty())
				{
					column.add(wrappedMuted("Nothing unpaid -- nice.", PAGE_WIDTH));
				}
				for (AdminPayout payout : safe(adminPayouts))
				{
					column.add(payoutCard(payout));
					column.add(verticalGap(6));
				}
			}
			else
			{
				column.add(verticalGap(8));
				column.add(wrappedMuted("Payouts and In-game open here; Reviews and Testimonials open the site's admin pages.", PAGE_WIDTH));
			}
		}
	}

	private class IngamePage extends Page
	{
		IngamePage()
		{
			super("In-game");
		}

		@Override
		boolean visible()
		{
			RemindersResponse.Tabs t = tabs();
			return t != null ? t.ingame : (lastReminders != null && lastReminders.admin != null);
		}

		@Override
		void onShown()
		{
			if (ingameEvents == null && !ingameEventsLoading)
			{
				ingameEventsLoading = true;
				adminListener.onIngameEventsRequested();
			}
		}

		@Override
		void build(JPanel column)
		{
			if (guideStep != null)
			{
				column.add(stepperCard());
				column.add(verticalGap(10));
			}

			List<IngameEvent> missing = safe(ingameEvents).stream().filter(ev -> !ev.addedIngame).collect(Collectors.toList());
			column.add(sectionLabel("Create in-game", ingameEvents == null ? -1 : missing.size()));
			column.add(verticalGap(6));
			if (ingameEventsLoading && ingameEvents == null)
			{
				column.add(wrappedMuted("Loading...", PAGE_WIDTH));
				return;
			}
			if (missing.isEmpty())
			{
				column.add(wrappedMuted("Everything's created in-game -- nice.", PAGE_WIDTH));
				return;
			}
			if (guideStep == null)
			{
				column.add(wrappedMuted("Pick one and the overlay walks you through the in-game form.", PAGE_WIDTH));
				column.add(verticalGap(6));
			}
			for (IngameEvent event : missing)
			{
				column.add(ingameEventCard(event));
				column.add(verticalGap(6));
			}
		}
	}

	private class SettingsPage extends Page
	{
		SettingsPage()
		{
			super("Settings");
		}

		@Override
		boolean visible()
		{
			// Seeing the tab is one grant; saving is still gated server-side
			// by manage_plugin_settings (branding.canConfigure mirrors it).
			RemindersResponse.Tabs t = tabs();
			return t != null ? t.settings : (branding != null && branding.canConfigure);
		}

		@Override
		void build(JPanel column)
		{
			boolean configured = branding.configured;
			if (settingsTheme == null)
			{
				settingsTheme = theme;
			}

			column.add(promptCard(configured ? "Clan settings" : "You're the first one here",
				configured ? "These apply to every member's plugin." : "Pick the name and colours every member's plugin will use.", null));
			column.add(verticalGap(10));

			JPanel form = new JPanel(new GridBagLayout());
			form.setOpaque(false);
			form.setAlignmentX(Component.LEFT_ALIGNMENT);
			GridBagConstraints c = new GridBagConstraints();
			c.insets = new Insets(0, 0, 6, 0);
			c.anchor = GridBagConstraints.WEST;
			c.fill = GridBagConstraints.HORIZONTAL;

			JTextField nameField = new JTextField(branding.clanName != null ? branding.clanName : "");
			formRow(form, c, 0, "Clan name", nameField);

			JLabel urlValue = smallLabel(siteUrl().replaceFirst("^https?://", ""), Color.WHITE);
			urlValue.setToolTipText("Per-client: change it under this plugin's settings (wrench icon)");
			formRow(form, c, 1, "Site URL", urlValue);

			JLabel themeLabel = smallMutedLabel("Theme");
			c.gridx = 0;
			c.gridy = 2;
			c.weightx = 0;
			c.gridwidth = 2;
			form.add(themeLabel, c);
			capHeight(form);
			column.add(form);

			JPanel swatches = new JPanel(new GridLayout(2, 2, 4, 4));
			swatches.setOpaque(false);
			swatches.setAlignmentX(Component.LEFT_ALIGNMENT);
			for (Theme option : Theme.values())
			{
				swatches.add(swatch(option, option == settingsTheme));
			}
			capHeight(swatches);
			column.add(swatches);
			column.add(verticalGap(10));

			JButton save = fullWidthButton(configured ? "Save for everyone" : "Finish setup");
			save.addActionListener(e -> {
				String name = nameField.getText().trim();
				if (name.isEmpty())
				{
					JOptionPane.showMessageDialog(ClanCompanionPanel.this, "Enter a clan name.", "Clan Settings", JOptionPane.WARNING_MESSAGE);
					return;
				}
				Theme chosen = settingsTheme != null ? settingsTheme : Theme.MOSS;
				settingsTheme = null;
				adminListener.onSaveClanSettingsRequested(name, chosen);
			});
			column.add(save);
		}
	}

	private void formRow(JPanel form, GridBagConstraints c, int row, String label, Component control)
	{
		JLabel key = smallMutedLabel(label);
		key.setPreferredSize(new Dimension(LABEL_COLUMN_WIDTH, key.getPreferredSize().height));
		c.gridx = 0;
		c.gridy = row;
		c.weightx = 0;
		c.gridwidth = 1;
		form.add(key, c);
		c.gridx = 1;
		c.weightx = 1;
		form.add(control, c);
	}

	/** One theme option: a colour square plus its name; the chosen one is lit. */
	private JPanel swatch(Theme option, boolean selected)
	{
		RoundedPanel cell = new RoundedPanel(selected ? TAB_ACTIVE : CARD_BACKGROUND, 6);
		cell.setLayout(new BoxLayout(cell, BoxLayout.X_AXIS));
		cell.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
		cell.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		cell.setToolTipText(option.label);

		JPanel square = new JPanel();
		square.setBackground(option.headerStart);
		square.setPreferredSize(new Dimension(12, 12));
		square.setMaximumSize(new Dimension(12, 12));
		square.setBorder(BorderFactory.createLineBorder(option.headerAccent));
		cell.add(square);
		cell.add(Box.createHorizontalStrut(6));

		String name = option.label.contains(" (") ? option.label.substring(0, option.label.indexOf(" (")) : option.label;
		cell.add(smallLabel(name + (selected ? "  ✓" : ""), selected ? Color.WHITE : ColorScheme.LIGHT_GRAY_COLOR));
		cell.add(Box.createHorizontalGlue());

		cell.addMouseListener(new MouseAdapter()
		{
			@Override
			public void mouseClicked(MouseEvent e)
			{
				settingsTheme = option;
				render();
			}
		});
		return cell;
	}

	/** A backlog bucket: label on the left, count on the right, the whole cell clickable. */
	private JPanel bucket(String label, String countText, boolean nonZero, boolean open, Runnable onClick)
	{
		RoundedPanel cell = new RoundedPanel(open ? TAB_ACTIVE : CARD_BACKGROUND, 6);
		cell.setLayout(new BoxLayout(cell, BoxLayout.X_AXIS));
		cell.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
		cell.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		cell.add(smallLabel(label, open ? Color.WHITE : ColorScheme.LIGHT_GRAY_COLOR));
		cell.add(Box.createHorizontalGlue());
		cell.add(boldLabel(countText, nonZero ? backlogColor : BACKLOG_ZERO_COLOR));
		cell.addMouseListener(new MouseAdapter()
		{
			@Override
			public void mouseClicked(MouseEvent e)
			{
				onClick.run();
			}
		});
		return cell;
	}

	private int adminBacklogTotal()
	{
		if (lastReminders == null || lastReminders.admin == null)
		{
			return 0;
		}
		RemindersResponse.AdminDigest admin = lastReminders.admin;
		return admin.unpaidPayoutsCount + admin.pendingGnomieReviews + admin.pendingTestimonials + (int) missingIngameCount();
	}

	private long missingIngameCount()
	{
		return ingameEvents == null ? 0 : ingameEvents.stream().filter(ev -> !ev.addedIngame).count();
	}

	/** The guide as a stepper: progress bar, step counter, one instruction, the value to enter in the prize colour. */
	private JPanel stepperCard()
	{
		GuideStep step = guideStep;
		RoundedPanel card = new RoundedPanel(tint, CARD_RADIUS);
		card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
		card.setBorder(BorderFactory.createEmptyBorder(CARD_PADDING, CARD_PADDING, CARD_PADDING, CARD_PADDING));
		card.setAlignmentX(Component.LEFT_ALIGNMENT);

		JPanel bar = new JPanel(new GridLayout(1, step.total, 2, 0));
		bar.setOpaque(false);
		bar.setAlignmentX(Component.LEFT_ALIGNMENT);
		for (int i = 1; i <= step.total; i++)
		{
			JPanel segment = new JPanel();
			segment.setBackground(i < step.index ? accent : i == step.index ? prizeColor : UNDERLINE_IDLE);
			segment.setPreferredSize(new Dimension(4, 4));
			bar.add(segment);
		}
		bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 4));
		card.add(bar);
		card.add(verticalGap(6));

		if (guidedEvent != null)
		{
			card.add(wrappedMuted(guidedEvent.title, CARD_TEXT_WIDTH));
		}
		card.add(smallLabel("STEP " + step.index + " OF " + step.total, accent));
		card.add(verticalGap(2));
		// The stepper is the one card whose headline is the prize colour
		// (chosen from the style mockups): the step you're on should read
		// as the hot item on the tab, not blend with the cards beneath it.
		card.add(wrappedBold(step.title, prizeColor, CARD_TEXT_WIDTH));
		card.add(verticalGap(2));
		String html = escapeHtml(step.instruction);
		if (step.target != null)
		{
			html += " <b style='color:#" + hex(prizeColor) + ";'>" + escapeHtml(step.target) + "</b>";
		}
		card.add(wrappedHtmlLabel(html, ColorScheme.LIGHT_GRAY_COLOR, FontManager.getRunescapeSmallFont(), CARD_TEXT_WIDTH));
		card.add(verticalGap(8));

		JPanel buttons = new JPanel(new GridLayout(1, 2, 5, 0));
		buttons.setOpaque(false);
		buttons.setAlignmentX(Component.LEFT_ALIGNMENT);
		JButton back = new JButton("‹ Back");
		back.setFocusPainted(false);
		back.setEnabled(step.index > 1);
		back.addActionListener(e -> adminListener.onGuideBackRequested());
		buttons.add(back);
		JButton next = new JButton("Next ›");
		next.setFocusPainted(false);
		next.setEnabled(step.index < step.total);
		next.setToolTipText("Move on once you've done this step, or if it doesn't advance on its own");
		next.addActionListener(e -> adminListener.onGuideNextRequested());
		buttons.add(next);
		capHeight(buttons);
		card.add(buttons);
		card.add(verticalGap(6));

		// A text link, not a third button: it can't be mis-hit for Next.
		JLabel cancel = linkLabel("Cancel guide", adminListener::onGuideCancelRequested);
		cancel.setHorizontalAlignment(SwingConstants.CENTER);
		cancel.setMaximumSize(new Dimension(Integer.MAX_VALUE, cancel.getPreferredSize().height));
		card.add(cancel);
		return card;
	}

	private JPanel ingameEventCard(IngameEvent event)
	{
		boolean guiding = guidedEvent != null && guidedEvent.id != null && guidedEvent.id.equals(event.id);
		RoundedPanel card = new RoundedPanel(guiding ? tint : CARD_BACKGROUND, CARD_RADIUS);
		card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
		card.setBorder(BorderFactory.createEmptyBorder(8, CARD_PADDING, 8, CARD_PADDING));
		card.setAlignmentX(Component.LEFT_ALIGNMENT);

		card.add(wrappedBold(event.title, cardTitle, CARD_TEXT_WIDTH));
		card.add(wrappedMuted(event.dateStr + " " + event.timeStr + " UTC" + (event.world != null ? "  ·  World " + event.world : ""), CARD_TEXT_WIDTH));
		if (guiding)
		{
			card.add(verticalGap(2));
			card.add(smallLabel("Guiding now", accent));
		}
		else if (guideStep == null)
		{
			card.add(verticalGap(6));
			JButton guideButton = fullWidthButton("Start guide");
			guideButton.addActionListener(e -> {
				guidedEvent = event;
				adminListener.onStartGuideRequested(event);
			});
			card.add(guideButton);
		}
		return card;
	}

	private JPanel payoutCard(AdminPayout payout)
	{
		RoundedPanel card = baseCard();
		card.add(boldLabel(payout.recipientRsn, cardTitle)); // RSNs are at most 12 chars -- always fits
		card.add(wrappedBold(payout.prize, prizeColor, CARD_TEXT_WIDTH));
		card.add(wrappedMuted(payout.competition, CARD_TEXT_WIDTH));
		card.add(verticalGap(6));
		JButton markPaid = fullWidthButton("Mark paid");
		markPaid.addActionListener(e -> {
			int confirmed = JOptionPane.showConfirmDialog(
				this,
				"Mark " + payout.prize + " as paid to " + payout.recipientRsn + "?\nA screenshot will be captured and attached automatically.",
				"Mark Paid",
				JOptionPane.YES_NO_OPTION
			);
			if (confirmed == JOptionPane.YES_OPTION)
			{
				adminListener.onMarkPaidRequested(payout.id, payout.recipientRsn, payout.prize);
			}
		});
		card.add(markPaid);
		return card;
	}

	// =====================================================================
	// Shared cards
	// =====================================================================

	/** Points · events this week · your SOTW placement, at a glance. */
	private JPanel statStrip(List<RemindersResponse.EventReminder> events)
	{
		RoundedPanel strip = new RoundedPanel(CARD_BACKGROUND, CARD_RADIUS);
		strip.setLayout(new GridLayout(1, 3, 0, 0));
		strip.setBorder(BorderFactory.createEmptyBorder(6, 4, 6, 4));
		strip.setAlignmentX(Component.LEFT_ALIGNMENT);

		int points = lastReminders.member != null ? lastReminders.member.points : 0;
		long signedUp = events.stream().filter(ev -> ev.signedUp).count();

		String placement = "–";
		String placementLabel = "SOTW";
		for (RemindersResponse.Competition competition : safe(lastReminders.competitions))
		{
			Integer mine = myRank(competition);
			if (mine != null)
			{
				placement = ordinal(mine);
				placementLabel = "botw".equals(competition.kind) ? "BOTW" : "sotw".equals(competition.kind) ? "SOTW" : "COMP";
				break;
			}
		}

		strip.add(stat(String.format("%,d", points), "POINTS"));
		strip.add(stat(events.size() + (signedUp > 0 ? " · " + signedUp + "✓" : ""), "EVENTS"));
		strip.add(stat(placement, placementLabel));
		return strip;
	}

	private JPanel stat(String value, String label)
	{
		JPanel cell = new JPanel();
		cell.setLayout(new BoxLayout(cell, BoxLayout.Y_AXIS));
		cell.setOpaque(false);
		JLabel v = new JLabel(value, SwingConstants.CENTER);
		v.setForeground(Color.WHITE);
		v.setFont(FontManager.getRunescapeBoldFont());
		v.setAlignmentX(Component.CENTER_ALIGNMENT);
		JLabel l = new JLabel(label, SwingConstants.CENTER);
		l.setForeground(Theme.MUTED.brighter());
		l.setFont(FontManager.getRunescapeSmallFont());
		l.setAlignmentX(Component.CENTER_ALIGNMENT);
		cell.add(v);
		cell.add(l);
		return cell;
	}

	private static Integer myRank(RemindersResponse.Competition competition)
	{
		for (RemindersResponse.Standing standing : safe(competition.standings))
		{
			if (standing.isMe)
			{
				return standing.rank;
			}
		}
		return competition.myPlacement != null ? competition.myPlacement.rank : null;
	}

	/** A tinted call-out card. With an action it's clickable end to end. */
	private JPanel promptCard(String title, String body, Runnable onClick)
	{
		RoundedPanel card = new RoundedPanel(tint, CARD_RADIUS);
		card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
		card.setBorder(BorderFactory.createEmptyBorder(8, CARD_PADDING, 8, CARD_PADDING));
		card.setAlignmentX(Component.LEFT_ALIGNMENT);
		card.add(wrappedBold(title, cardTitle, CARD_TEXT_WIDTH));
		card.add(wrappedMuted(body, CARD_TEXT_WIDTH));
		if (onClick != null)
		{
			card.add(verticalGap(2));
			card.add(smallLabel("Open settings ›", accent));
			card.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
			card.addMouseListener(new MouseAdapter()
			{
				@Override
				public void mouseClicked(MouseEvent e)
				{
					onClick.run();
				}
			});
		}
		return card;
	}

	private JPanel eventCard(RemindersResponse.EventReminder event)
	{
		RoundedPanel card = baseCard();
		boolean expanded = expandedEventIds.contains(event.id);

		JPanel row = new JPanel();
		row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
		row.setOpaque(false);
		row.setAlignmentX(Component.LEFT_ALIGNMENT);
		row.add(statusDot(event.signedUp ? theme.signedUp() : NOT_SIGNED_UP_COLOR));
		row.add(Box.createHorizontalStrut(6));

		JPanel textCol = new JPanel();
		textCol.setLayout(new BoxLayout(textCol, BoxLayout.Y_AXIS));
		textCol.setOpaque(false);

		// The check is white so it stands off the (accent-coloured) title.
		String titleHtml = event.signedUp
			? escapeHtml(event.title) + " <span style='color:#ffffff;'>&#10003;</span>"
			: escapeHtml(event.title);
		textCol.add(wrappedHtmlLabel(titleHtml, cardTitle, FontManager.getRunescapeBoldFont(), EVENT_TEXT_WIDTH));

		String when = formatEventTime(event.startTime);
		String location = event.meetLocation != null && !event.meetLocation.trim().isEmpty() ? event.meetLocation.trim() : null;
		textCol.add(wrappedMuted(location != null ? (when + "  ·  " + location) : when, EVENT_TEXT_WIDTH));

		row.add(textCol);
		card.add(row);

		if (expanded)
		{
			card.add(verticalGap(6));
			addDetailIfPresent(card, event.description);
			addDetailIfPresent(card, event.requirements != null ? "Requires: " + event.requirements : null);
			addDetailIfPresent(card, event.prizePool != null ? "Prize: " + event.prizePool : null);
			addDetailIfPresent(card, event.hostRsn != null ? "Host: " + event.hostRsn : null);
			card.add(verticalGap(8));
			card.add(checkInButton(event));
		}

		card.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		card.addMouseListener(new MouseAdapter()
		{
			@Override
			public void mouseClicked(MouseEvent e)
			{
				if (expanded)
				{
					expandedEventIds.remove(event.id);
				}
				else
				{
					expandedEventIds.add(event.id);
				}
				render();
			}
		});
		return card;
	}

	private void addDetailIfPresent(JPanel card, String text)
	{
		if (text == null || text.trim().isEmpty())
		{
			return;
		}
		card.add(wrappedMuted(text.trim(), CARD_TEXT_WIDTH));
	}

	private JButton checkInButton(RemindersResponse.EventReminder event)
	{
		JButton button = fullWidthButton(event.signedUp ? "Remove check-in" : "Check in");
		if (event.signedUp)
		{
			button.addActionListener(e -> {
				int confirmed = JOptionPane.showConfirmDialog(this, "Remove your check-in for \"" + event.title + "\"?", "Remove Check-In", JOptionPane.YES_NO_OPTION);
				if (confirmed == JOptionPane.YES_OPTION)
				{
					checkInListener.onRemoveCheckInRequested(event.id);
				}
			});
		}
		else
		{
			button.addActionListener(e -> {
				String code = null;
				if (event.requiresCode)
				{
					code = JOptionPane.showInputDialog(this, "This event requires a check-in code:", "Check In", JOptionPane.PLAIN_MESSAGE);
					if (code == null)
					{
						return;
					}
					if (code.trim().isEmpty())
					{
						JOptionPane.showMessageDialog(this, "Enter the check-in code.", "Check In", JOptionPane.WARNING_MESSAGE);
						return;
					}
				}
				checkInListener.onCheckInRequested(event.id, code);
			});
		}
		return button;
	}

	private static String competitionHeading(RemindersResponse.Competition competition)
	{
		if ("sotw".equals(competition.kind))
		{
			return "Skill of the Week";
		}
		if ("botw".equals(competition.kind))
		{
			return "Boss of the Week";
		}
		return "Competition";
	}

	private JPanel competitionCard(RemindersResponse.Competition competition)
	{
		RoundedPanel card = baseCard();
		card.add(wrappedBold(competition.title, cardTitle, CARD_TEXT_WIDTH));
		String meta = prettyMetric(competition.metric)
			+ (competition.endsAt != null ? "  ·  ends " + formatEventTime(competition.endsAt) : "")
			+ (competition.participantCount > 0 ? "  ·  " + competition.participantCount + " competing" : "");
		card.add(wrappedMuted(meta, CARD_TEXT_WIDTH));
		card.add(verticalGap(6));

		List<RemindersResponse.Standing> standings = safe(competition.standings);
		if (standings.isEmpty())
		{
			card.add(wrappedMuted("No progress tracked yet.", CARD_TEXT_WIDTH));
			return card;
		}

		boolean meInTop = false;
		for (RemindersResponse.Standing standing : standings)
		{
			card.add(standingRow(standing));
			meInTop |= standing.isMe;
		}

		if (!meInTop && competition.myPlacement != null)
		{
			card.add(verticalGap(4));
			card.add(smallMutedLabel("· · ·"));
			card.add(verticalGap(2));
			RemindersResponse.Standing mine = competition.myPlacement;
			mine.isMe = true;
			card.add(standingRow(mine));
		}
		else if (!meInTop)
		{
			card.add(verticalGap(4));
			card.add(wrappedMuted("You're not on the board yet.", CARD_TEXT_WIDTH));
		}
		return card;
	}

	private JPanel standingRow(RemindersResponse.Standing standing)
	{
		JPanel row = new JPanel();
		row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
		row.setOpaque(standing.isMe);
		row.setBackground(tint);
		row.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
		row.setAlignmentX(Component.LEFT_ALIGNMENT);
		row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));

		Color nameColor = standing.isMe ? accent : Color.WHITE;
		JLabel rank = smallLabel(ordinal(standing.rank), standing.isMe ? accent : ColorScheme.LIGHT_GRAY_COLOR);
		rank.setPreferredSize(new Dimension(30, rank.getPreferredSize().height));
		rank.setMinimumSize(rank.getPreferredSize());
		rank.setMaximumSize(rank.getPreferredSize());
		row.add(rank);

		String nameText = standing.isMe ? standing.rsn + "  (you)" : standing.rsn;
		row.add(standing.isMe ? boldLabel(nameText, nameColor) : smallLabel(nameText, nameColor));
		row.add(Box.createHorizontalStrut(6));
		row.add(Box.createHorizontalGlue());

		// The number must never clip: fixed slot on the right, the
		// (12-char max) RSN takes whatever's left.
		JLabel gained = smallLabel(String.format("%,d", standing.gained), standing.isMe ? accent : ColorScheme.LIGHT_GRAY_COLOR);
		gained.setMinimumSize(gained.getPreferredSize());
		gained.setMaximumSize(gained.getPreferredSize());
		row.add(gained);
		return row;
	}

	private JPanel announcementCard(RemindersResponse.Announcement announcement)
	{
		RoundedPanel card = baseCard();
		String titleHtml = announcement.pinned
			? String.format("<span style='color:#%s;'>&#9679;</span> %s", hex(prizeColor), escapeHtml(announcement.title))
			: escapeHtml(announcement.title);
		card.add(wrappedHtmlLabel(titleHtml, cardTitle, FontManager.getRunescapeBoldFont(), CARD_TEXT_WIDTH));
		if (announcement.snippet != null && !announcement.snippet.isEmpty())
		{
			card.add(wrappedMuted(announcement.snippet, CARD_TEXT_WIDTH));
		}
		if (announcement.createdAt != null)
		{
			card.add(smallMutedLabel((announcement.pinned ? "Pinned  ·  " : "") + formatEventTime(announcement.createdAt)));
		}
		return card;
	}

	private JPanel prizeCard(RemindersResponse.PendingPrize prize)
	{
		RoundedPanel card = baseCard();
		card.add(wrappedBold(prize.prize, cardTitle, CARD_TEXT_WIDTH));
		card.add(wrappedMuted(prize.competition, CARD_TEXT_WIDTH));
		return card;
	}

	// =====================================================================
	// Site
	// =====================================================================

	private String siteUrl()
	{
		HttpUrl site = ClanSiteApiClient.parseSiteUrl(config.siteUrl());
		return site != null ? ClanSiteApiClient.origin(site) : "";
	}

	/** Same rule as ClanSiteApiClient.isLinked: a key, issued by the site currently configured. */
	private boolean hasTokenForSite()
	{
		String apiKey = config.apiKey();
		String site = siteUrl();
		return apiKey != null && !apiKey.trim().isEmpty() && !site.isEmpty() && site.equals(config.linkedSite());
	}

	private void openSite()
	{
		openSitePath("");
	}

	private void openSitePath(String path)
	{
		if (siteUrl().isEmpty())
		{
			return;
		}
		LinkBrowser.browse(siteUrl() + path);
	}

	// =====================================================================
	// Primitives
	// =====================================================================

	private RoundedPanel baseCard()
	{
		RoundedPanel card = new RoundedPanel(CARD_BACKGROUND, CARD_RADIUS);
		card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
		card.setBorder(BorderFactory.createEmptyBorder(8, CARD_PADDING, 8, CARD_PADDING));
		card.setAlignmentX(Component.LEFT_ALIGNMENT);
		return card;
	}

	private JLabel sectionLabel(String title, int count)
	{
		JLabel label = new JLabel(count >= 0 ? (title.toUpperCase() + "  (" + count + ")") : title.toUpperCase());
		label.setForeground(accent);
		label.setFont(FontManager.getRunescapeSmallFont());
		label.setAlignmentX(Component.LEFT_ALIGNMENT);
		label.setBorder(BorderFactory.createEmptyBorder(0, 2, 0, 0));
		return label;
	}

	/** A clickable text link in the accent colour. */
	private JLabel linkLabel(String text, Runnable onClick)
	{
		JLabel label = new JLabel("<html><u>" + escapeHtml(text) + "</u></html>");
		label.setForeground(accent);
		label.setFont(FontManager.getRunescapeSmallFont());
		label.setAlignmentX(Component.LEFT_ALIGNMENT);
		label.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		label.addMouseListener(new MouseAdapter()
		{
			@Override
			public void mouseClicked(MouseEvent e)
			{
				onClick.run();
			}
		});
		return label;
	}

	private static JButton fullWidthButton(String text)
	{
		JButton button = new JButton(text);
		button.setFocusPainted(false);
		button.setAlignmentX(Component.LEFT_ALIGNMENT);
		button.setMaximumSize(new Dimension(Integer.MAX_VALUE, button.getPreferredSize().height));
		return button;
	}

	/** Lets a grid/row fill the column's width without BoxLayout stretching it vertically. */
	private static void capHeight(JPanel panel)
	{
		panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, panel.getPreferredSize().height));
	}

	private static JPanel statusDot(Color color)
	{
		JPanel dot = new JPanel()
		{
			@Override
			protected void paintComponent(Graphics g)
			{
				Graphics2D g2 = (Graphics2D) g.create();
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(color);
				g2.fillOval(0, 2, 8, 8);
				g2.dispose();
			}
		};
		dot.setOpaque(false);
		dot.setPreferredSize(new Dimension(10, 12));
		dot.setMaximumSize(new Dimension(10, 12));
		return dot;
	}

	/**
	 * A label that wraps instead of clipping: Swing's JLabel only wraps when
	 * its text is HTML with an explicit width. Use for anything whose length
	 * isn't under our control; plain labels only for strings known to be short.
	 */
	private static JLabel wrappedLabel(String text, Color color, Font font, int width)
	{
		return wrappedHtmlLabel(escapeHtml(text == null ? "" : text), color, font, width);
	}

	private static JLabel wrappedHtmlLabel(String innerHtml, Color color, Font font, int width)
	{
		JLabel label = new JLabel("<html><div style='width:" + width + "px;'>" + innerHtml + "</div></html>");
		label.setForeground(color);
		label.setFont(font);
		label.setAlignmentX(Component.LEFT_ALIGNMENT);
		return label;
	}

	private static JLabel wrappedBold(String text, Color color, int width)
	{
		return wrappedLabel(text, color, FontManager.getRunescapeBoldFont(), width);
	}

	private static JLabel wrappedMuted(String text, int width)
	{
		return wrappedLabel(text, ColorScheme.LIGHT_GRAY_COLOR, FontManager.getRunescapeSmallFont(), width);
	}

	private static JLabel boldLabel(String text)
	{
		return boldLabel(text, Color.WHITE);
	}

	private static JLabel boldLabel(String text, Color color)
	{
		JLabel label = new JLabel(text);
		label.setForeground(color);
		label.setFont(FontManager.getRunescapeBoldFont());
		label.setAlignmentX(Component.LEFT_ALIGNMENT);
		return label;
	}

	private static JLabel smallLabel(String text, Color color)
	{
		JLabel label = new JLabel(text);
		label.setForeground(color);
		label.setFont(FontManager.getRunescapeSmallFont());
		label.setAlignmentX(Component.LEFT_ALIGNMENT);
		return label;
	}

	private static JLabel smallMutedLabel(String text)
	{
		return smallLabel(text, ColorScheme.LIGHT_GRAY_COLOR);
	}

	private static Component verticalGap(int height)
	{
		return Box.createVerticalStrut(height);
	}

	private static String ordinal(int n)
	{
		int mod100 = n % 100;
		if (mod100 >= 11 && mod100 <= 13)
		{
			return n + "th";
		}
		switch (n % 10)
		{
			case 1:
				return n + "st";
			case 2:
				return n + "nd";
			case 3:
				return n + "rd";
			default:
				return n + "th";
		}
	}

	/** WOM metric keys are snake_case ("theatre_of_blood") -- make them readable. */
	private static String prettyMetric(String metric)
	{
		if (metric == null || metric.isEmpty())
		{
			return "";
		}
		StringBuilder out = new StringBuilder();
		for (String word : metric.split("_"))
		{
			if (word.isEmpty())
			{
				continue;
			}
			if (out.length() > 0)
			{
				out.append(' ');
			}
			out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
		}
		return out.toString();
	}

	private static String formatEventTime(String isoStartTime)
	{
		if (isoStartTime == null)
		{
			return "Time TBD";
		}
		try
		{
			OffsetDateTime utc = OffsetDateTime.parse(isoStartTime);
			return utc.atZoneSameInstant(ZoneId.systemDefault()).format(EVENT_TIME_FORMAT);
		}
		catch (DateTimeParseException e)
		{
			return isoStartTime;
		}
	}

	private static <T> List<T> safe(List<T> list)
	{
		return list == null ? Collections.emptyList() : list;
	}

	private static String hex(Color c)
	{
		return String.format("%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
	}

	private static Color mix(Color a, Color b, float amountOfA)
	{
		float t = Math.max(0f, Math.min(1f, amountOfA));
		return new Color(
			Math.round(a.getRed() * t + b.getRed() * (1 - t)),
			Math.round(a.getGreen() * t + b.getGreen() * (1 - t)),
			Math.round(a.getBlue() * t + b.getBlue() * (1 - t)));
	}

	private static String escapeHtml(String s)
	{
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	/** The page column: tracks the viewport's width so text wraps instead of scrolling sideways. */
	private static class ScrollColumn extends JPanel implements Scrollable
	{
		@Override
		public Dimension getPreferredScrollableViewportSize()
		{
			return getPreferredSize();
		}

		@Override
		public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction)
		{
			return 16;
		}

		@Override
		public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction)
		{
			return Math.max(16, visibleRect.height - 16);
		}

		@Override
		public boolean getScrollableTracksViewportWidth()
		{
			return true;
		}

		@Override
		public boolean getScrollableTracksViewportHeight()
		{
			return false;
		}
	}

	/** Rounded-rect background panel -- Swing has no built-in card component. */
	private static class RoundedPanel extends JPanel
	{
		private final Color background;
		private final Color backgroundEnd;
		private final int radius;

		RoundedPanel(Color background, int radius)
		{
			this(background, null, radius);
		}

		RoundedPanel(Color background, Color backgroundEnd, int radius)
		{
			this.background = background;
			this.backgroundEnd = backgroundEnd;
			this.radius = radius;
			setOpaque(false);
		}

		// Stretches to the column's width while capping height at what the
		// children need, however many get added after construction.
		@Override
		public Dimension getMaximumSize()
		{
			return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
		}

		@Override
		protected void paintComponent(Graphics g)
		{
			Graphics2D g2 = (Graphics2D) g.create();
			g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			if (backgroundEnd != null)
			{
				g2.setPaint(new GradientPaint(0, 0, background, getWidth() * 0.3f, getHeight(), backgroundEnd));
			}
			else
			{
				g2.setColor(background);
			}
			g2.fillRoundRect(0, 0, getWidth(), getHeight(), radius, radius);
			g2.dispose();
			super.paintComponent(g);
		}
	}
}
