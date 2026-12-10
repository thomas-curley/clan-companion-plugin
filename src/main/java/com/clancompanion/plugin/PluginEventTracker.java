package com.clancompanion.plugin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.runelite.api.Client;
import net.runelite.api.Quest;
import net.runelite.api.QuestState;
import net.runelite.api.Skill;

/**
 * Owns all local detection state for real-time event reporting, so
 * ClanCompanionPlugin's @Subscribe handlers stay thin. Nothing here is a static
 * reference table -- quest/skill lists come from RuneLite's own Quest/Skill
 * enums, not a hand-maintained copy.
 */
class PluginEventTracker
{
	// KC "milestone" is stateless (any exact multiple of 50) rather than a
	// tracked baseline -- immune to duplicate chat-line replay on
	// login/world-hop, since the server-side (user, boss, kc) dedupe already
	// prevents a genuine re-report of the same number.
	private static final int KC_MILESTONE_STEP = 50;

	private static final Pattern KC_PATTERN = Pattern.compile(
		"Your (?<boss>.+) kill count is: ?(?<kc>[\\d,]+)\\.?", Pattern.CASE_INSENSITIVE);

	// OSRS's exact clue-completion wording varies slightly by context -- this
	// covers the common "You have completed [wordform] X Treasure Trail"
	// phrasing. Verify against live game text and refine if a tier is missed
	// -- this needs a real RuneLite session to confirm, not just review.
	private static final Pattern CLUE_PATTERN = Pattern.compile(
		"You have completed [^.]*\\b(?<tier>easy|medium|hard|elite|master)\\b[^.]*Treasure Trail", Pattern.CASE_INSENSITIVE);

	private static final String[] PET_MESSAGES = {
		"You have a funny feeling like you would be followed",
		"You have a funny feeling like you're being followed",
		"You feel something weird sneaking into your backpack",
	};

	private final Map<Skill, Integer> skillBaselines = new EnumMap<>(Skill.class);
	private final Set<Quest> knownFinishedQuests = new HashSet<>();
	private boolean questBaselineSeeded = false;
	private Instant loginStableAt;

	/** Call once when the game state becomes LOGGED_IN -- guards chat-based
	 * detection against replayed chat history on login/world-hop. */
	void onLogin()
	{
		loginStableAt = Instant.now().plusSeconds(2);
	}

	private boolean pastLoginGrace()
	{
		return loginStableAt != null && Instant.now().isAfter(loginStableAt);
	}

	/**
	 * Returns the new level if this is a genuine level-up, else -1.
	 * StatChanged fires once per skill right after login as RuneLite syncs
	 * client-side state, not just on real advances -- the first call per
	 * skill only seeds the baseline and never reports a level-up.
	 */
	int onStatChanged(Skill skill, int realLevel)
	{
		Integer baseline = skillBaselines.get(skill);
		skillBaselines.put(skill, realLevel);
		if (baseline == null)
		{
			return -1;
		}
		return realLevel > baseline ? realLevel : -1;
	}

	/** Seeds the "already finished" quest set without reporting anything -- call once per login. */
	void seedQuestBaseline(Client client)
	{
		knownFinishedQuests.clear();
		for (Quest quest : Quest.values())
		{
			if (quest.getState(client) == QuestState.FINISHED)
			{
				knownFinishedQuests.add(quest);
			}
		}
		questBaselineSeeded = true;
	}

	/** Returns newly-finished quest names since the baseline was seeded. */
	List<String> checkNewlyFinishedQuests(Client client)
	{
		List<String> newlyFinished = new ArrayList<>();
		if (!questBaselineSeeded)
		{
			return newlyFinished;
		}
		for (Quest quest : Quest.values())
		{
			if (quest.getState(client) == QuestState.FINISHED && knownFinishedQuests.add(quest))
			{
				newlyFinished.add(quest.getName());
			}
		}
		return newlyFinished;
	}

	KcMatch matchKc(String message)
	{
		if (!pastLoginGrace())
		{
			return null;
		}
		Matcher m = KC_PATTERN.matcher(message);
		if (!m.find())
		{
			return null;
		}
		int kc;
		try
		{
			kc = Integer.parseInt(m.group("kc").replace(",", ""));
		}
		catch (NumberFormatException e)
		{
			return null;
		}
		if (kc % KC_MILESTONE_STEP != 0)
		{
			return null;
		}
		return new KcMatch(m.group("boss").trim(), kc);
	}

	String matchClueTier(String message)
	{
		if (!pastLoginGrace())
		{
			return null;
		}
		Matcher m = CLUE_PATTERN.matcher(message);
		return m.find() ? m.group("tier").toLowerCase() : null;
	}

	boolean isPetMessage(String message)
	{
		if (!pastLoginGrace())
		{
			return false;
		}
		for (String prefix : PET_MESSAGES)
		{
			if (message.startsWith(prefix))
			{
				return true;
			}
		}
		return false;
	}

	static class KcMatch
	{
		final String boss;
		final int kc;

		KcMatch(String boss, int kc)
		{
			this.boss = boss;
			this.kc = kc;
		}
	}
}
