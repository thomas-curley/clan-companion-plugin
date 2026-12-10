package com.clancompanion.plugin;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

/** Launches a development RuneLite client with this plugin loaded: ./gradlew run */
public class ClanCompanionPluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(ClanCompanionPlugin.class);
		RuneLite.main(args);
	}
}
