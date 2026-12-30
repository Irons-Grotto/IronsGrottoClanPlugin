package com.ironsgrotto;

import java.awt.Color;
import net.runelite.client.config.Alpha;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.ui.overlay.components.ComponentConstants;

@ConfigGroup(IronsGrottoConfig.GROUP)
public interface IronsGrottoConfig extends Config
{
	String GROUP = "ironsgrotto";
	String DEFAULT_API_BASE_URL = "https://ironsgrotto.xyz";
	String SEND_CHARACTER_KEY = "sendCharacter";
	/** The Plugin Hub reviewers' wording for opt-in uploads (runelite/plugin-hub#16809). Don't reword it. */
	String SEND_CHARACTER_WARNING = "This feature submits your IP address and various account data to a 3rd-party server not controlled or verified by Runelite developers.";

	@ConfigSection(
		name = "Notifications",
		description = "What the plugin shows in game",
		position = 1
	)
	String notificationsSection = "notifications";

	@ConfigSection(
		name = "Overlay",
		description = "SOTW/BOTW standings on the game screen",
		position = 2
	)
	String overlaySection = "overlay";

	@ConfigSection(
		name = "Advanced",
		description = "For plugin development",
		position = 3,
		closedByDefault = true
	)
	String advancedSection = "advanced";

	@ConfigItem(
		keyName = SEND_CHARACTER_KEY,
		name = "Send my character",
		description = "Lets the clan logo in your equipment tab put your character and worn equipment on your clan profile",
		warning = SEND_CHARACTER_WARNING,
		position = 0
	)
	default boolean sendCharacter()
	{
		return false;
	}

	@ConfigItem(
		keyName = "chatFeedback",
		name = "Chat messages",
		description = "Confirm recorded drops, log slots and pets in chat",
		section = notificationsSection,
		position = 0
	)
	default boolean chatFeedback()
	{
		return true;
	}

	@ConfigItem(
		keyName = "showMotd",
		name = "Message of the day",
		description = "Show the clan's message of the day in chat when you log in",
		section = notificationsSection,
		position = 1
	)
	default boolean showMotd()
	{
		return true;
	}

	@ConfigItem(
		keyName = "showBroadcasts",
		name = "Clan broadcasts",
		description = "Show clan broadcasts in chat, such as an event going live",
		section = notificationsSection,
		position = 3
	)
	default boolean showBroadcasts()
	{
		return true;
	}

	@ConfigItem(
		keyName = "chatCommands",
		name = "Chat commands",
		description = "Answer !rank, !wins, !showcase, !rarest and !events in chat for clan members",
		section = notificationsSection,
		position = 2
	)
	default boolean chatCommands()
	{
		return true;
	}

	@ConfigItem(
		keyName = "debug",
		name = "Debug messages",
		description = "Show every server response in chat",
		section = notificationsSection,
		position = 3
	)
	default boolean debug()
	{
		return false;
	}

	@ConfigItem(
		keyName = "showEventOverlay",
		name = "Show SOTW/BOTW overlay",
		description = "Standings on the game screen. Hold Alt to drag it, and drag an edge to resize; taller shows more rows",
		section = overlaySection,
		position = 0
	)
	default boolean showEventOverlay()
	{
		return false;
	}

	@Alpha
	@ConfigItem(
		keyName = "overlayBackground",
		name = "Background",
		description = "The overlay's background colour; lower the opacity to see the game through it",
		section = overlaySection,
		position = 1
	)
	default Color overlayBackground()
	{
		return ComponentConstants.STANDARD_BACKGROUND_COLOR;
	}

	@ConfigItem(
		keyName = "apiBaseUrl",
		name = "Server URL",
		description = "For local development only",
		section = advancedSection
	)
	default String apiBaseUrl()
	{
		return DEFAULT_API_BASE_URL;
	}

}
