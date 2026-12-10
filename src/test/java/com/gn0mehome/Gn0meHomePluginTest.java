package com.gn0mehome;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

/** Launches a development RuneLite client with this plugin loaded: ./gradlew run */
public class Gn0meHomePluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(Gn0meHomePlugin.class);
		RuneLite.main(args);
	}
}
