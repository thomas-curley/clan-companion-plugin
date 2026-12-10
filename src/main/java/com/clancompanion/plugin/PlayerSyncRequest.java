package com.clancompanion.plugin;

/** Body for POST /api/plugin/sync. */
class PlayerSyncRequest
{
	final String accountType;
	final Integer combatLevel;
	final Integer totalLevel;
	final Long totalXp;

	PlayerSyncRequest(String accountType, Integer combatLevel, Integer totalLevel, Long totalXp)
	{
		this.accountType = accountType;
		this.combatLevel = combatLevel;
		this.totalLevel = totalLevel;
		this.totalXp = totalXp;
	}
}
