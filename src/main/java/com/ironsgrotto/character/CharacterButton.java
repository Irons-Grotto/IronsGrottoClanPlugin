package com.ironsgrotto.character;

import com.ironsgrotto.session.AccountSession;
import com.ironsgrotto.ui.CrestButton;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Client;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetPositionMode;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.Subscribe;

/**
 * The crest button on the equipment tab: pressing it puts the member's
 * character on their clan profile ({@link CharacterSync}).
 *
 * Top left, the corner the game leaves empty: the right-hand one is where the
 * quiver's extra ammo slot appears.
 */
@Singleton
public class CharacterButton
{
	private static final int SIZE = 24;
	private static final int MARGIN = 6;

	private final Client client;
	private final ClientThread clientThread;
	private final AccountSession session;
	private final CharacterSync sync;

	@Inject
	CharacterButton(Client client, ClientThread clientThread, AccountSession session, CharacterSync sync)
	{
		this.client = client;
		this.clientThread = clientThread;
		this.session = session;
		this.sync = sync;
	}

	public void startUp()
	{
		clientThread.invokeLater(this::add);
	}

	public void shutDown()
	{
		clientThread.invokeLater(() ->
		{
			Widget parent = client.getWidget(InterfaceID.Wornitems.UNIVERSE);
			if (parent != null)
			{
				CrestButton.remove(parent);
			}
		});
	}

	@Subscribe
	public void onWidgetLoaded(WidgetLoaded event)
	{
		if (event.getGroupId() == InterfaceID.WORNITEMS)
		{
			clientThread.invokeLater(this::add);
		}
	}

	/** Covers a login (no account yet when the tab loads) and another plugin clearing the tab. */
	@Subscribe
	public void onGameTick(GameTick tick)
	{
		add();
	}

	private void add()
	{
		Widget parent = client.getWidget(InterfaceID.Wornitems.UNIVERSE);
		// Only for an account the plugin tracks (not on excluded world types).
		if (parent == null || session.getIdentity() == null || CrestButton.isOn(parent))
		{
			return;
		}

		CrestButton.add(parent, MARGIN, MARGIN, SIZE, WidgetPositionMode.ABSOLUTE_LEFT, WidgetPositionMode.ABSOLUTE_TOP,
			"Update clan character", sync::request);
		parent.revalidate();
	}
}
