package com.clancompanion.plugin;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.Range;

/**
 * Per-member settings: which clan website to use, and this member's link to
 * it. Everything clan-wide (clan name, colour theme) comes from the website
 * instead, since RuneLite config is per-user.
 */
@ConfigGroup(ClanCompanionPlugin.CONFIG_GROUP)
public interface ClanCompanionConfig extends Config
{
	@ConfigItem(
		keyName = "siteUrl",
		name = "Clan website URL",
		description = "Your clan website's address, e.g. https://www.example.com. Your clan's staff can tell you what to enter. Changing it unlinks this client.",
		position = 1
	)
	default String siteUrl()
	{
		return "";
	}

	@ConfigItem(
		keyName = "apiKey",
		name = "Linked client key",
		description = "Set automatically when you link this client from the panel. You don't need to enter anything here. Clear it to unlink.",
		secret = true,
		position = 2
	)
	default String apiKey()
	{
		return "";
	}

	@ConfigItem(
		keyName = "linkedSite",
		name = "",
		description = "The website that issued the linked client key. The key is only ever sent there.",
		hidden = true
	)
	default String linkedSite()
	{
		return "";
	}

	@Range(min = 5, max = 60)
	@ConfigItem(
		keyName = "pollIntervalMinutes",
		name = "Poll interval (minutes)",
		description = "How often to check your clan website for new events, announcements and prizes (5 minutes minimum)",
		position = 3
	)
	default int pollIntervalMinutes()
	{
		return 5;
	}

	@ConfigItem(
		keyName = "notifyEvents",
		name = "Notify about events",
		description = "Show a tray notification for new upcoming events"
	)
	default boolean notifyEvents()
	{
		return true;
	}

	@ConfigItem(
		keyName = "notifyPrizes",
		name = "Notify about my pending prizes",
		description = "Show a tray notification when you have a new unpaid prize"
	)
	default boolean notifyPrizes()
	{
		return true;
	}

	@ConfigItem(
		keyName = "notifyAdmin",
		name = "Notify about admin backlog",
		description = "Show a tray notification for pending payouts/reviews (staff only -- no-op if you're not staff)"
	)
	default boolean notifyAdmin()
	{
		return true;
	}

	@ConfigItem(
		keyName = "notifyAnnouncements",
		name = "Notify about announcements",
		description = "Show a tray notification when the clan posts a new announcement"
	)
	default boolean notifyAnnouncements()
	{
		return true;
	}

	// These toggles only suppress the local tray toast for that event type --
	// the report is still sent to the site and points are still earned
	// either way. Turning off a notification shouldn't cost anyone points.

	@ConfigItem(
		keyName = "notifyLevelUps",
		name = "Notify: Level-ups",
		description = "Show a tray toast on skill level-ups (points are earned either way)"
	)
	default boolean notifyLevelUps()
	{
		return true;
	}

	@ConfigItem(
		keyName = "notifyQuests",
		name = "Notify: Quest completions",
		description = "Show a tray toast on quest completions (points are earned either way)"
	)
	default boolean notifyQuests()
	{
		return true;
	}

	@ConfigItem(
		keyName = "notifyKcMilestones",
		name = "Notify: Boss KC milestones",
		description = "Show a tray toast on boss kill-count milestones (points are earned either way)"
	)
	default boolean notifyKcMilestones()
	{
		return true;
	}

	@ConfigItem(
		keyName = "notifyClueScrolls",
		name = "Notify: Clue scrolls",
		description = "Show a tray toast on clue scroll completions (points are earned either way)"
	)
	default boolean notifyClueScrolls()
	{
		return true;
	}

	@ConfigItem(
		keyName = "notifyPetDrops",
		name = "Notify: Pet drops",
		description = "Show a tray toast on pet drops (points are earned either way)"
	)
	default boolean notifyPetDrops()
	{
		return true;
	}

	@ConfigItem(
		keyName = "attachPayoutScreenshot",
		name = "Staff: attach payout screenshot",
		description = "When you mark a payout paid from the panel, capture the game screen and upload it to your clan website as proof of payment"
	)
	default boolean attachPayoutScreenshot()
	{
		return true;
	}
}
