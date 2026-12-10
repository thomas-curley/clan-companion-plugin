package com.clancompanion.plugin;

import java.util.List;

/** Mirrors the JSON shape returned by the clan site's GET /api/plugin/reminders. */
public class RemindersResponse extends ClanSiteApiClient.ApiResponse
{
	public Member member;
	public List<EventReminder> events;
	public List<PendingPrize> myPendingPrizes;
	public AdminDigest admin;
	public Branding branding;
	/** Which panel tabs this member may see -- role permissions managed on the site; null from an older site means "everything". */
	public Tabs tabs;

	/**
	 * Clan-wide plugin settings, set once by the owner and served to every
	 * member -- the panel's header name, notification prefix and colour
	 * theme all come from here, never from anything compiled in.
	 */
	public static class Branding
	{
		public String clanName;
		public String theme;
		public boolean configured;
		/** Whether this member may set/change these (manage_plugin_settings). */
		public boolean canConfigure;
	}

	public static class Tabs
	{
		public boolean home;
		public boolean events;
		public boolean standings;
		public boolean backlog;
		public boolean ingame;
		public boolean settings;
	}

	public static class Member
	{
		public String rsn;
		public String clanRank;
		public int points;
	}

	public static class EventReminder
	{
		public String id;
		public String title;
		public String startTime;
		public Integer world;
		public String meetLocation;
		public boolean signedUp;
		public String description;
		public String requirements;
		public String prizePool;
		public String hostRsn;
		public boolean requiresCode;
	}

	public static class PendingPrize
	{
		public String prize;
		public String competition;
	}

	public List<Announcement> announcements;
	public List<Competition> competitions;

	public static class Announcement
	{
		public String id;
		public String title;
		public String snippet;
		public boolean pinned;
		public String createdAt;
	}

	/** An active clan competition with the top of the table and this member's own placement. */
	public static class Competition
	{
		public int womId;
		public String title;
		public String metric;
		/** sotw | botw | other -- from the metric, for the section label. */
		public String kind;
		public String endsAt;
		public int participantCount;
		public List<Standing> standings;
		/** Null if this member isn't a participant (or WOM hasn't tracked them yet). */
		public Standing myPlacement;
	}

	public static class Standing
	{
		public int rank;
		public String rsn;
		public long gained;
		public boolean isMe;
	}

	public static class AdminDigest
	{
		public int unpaidPayoutsCount;
		public String unpaidPayoutsTotal;
		public int pendingGnomieReviews;
		public int pendingTestimonials;
	}
}
