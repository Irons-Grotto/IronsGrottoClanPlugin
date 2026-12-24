package com.ironsgrotto.progress;

import com.ironsgrotto.session.AccountSession;
import com.ironsgrotto.ui.CrestButton;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Client;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetPositionMode;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.SpriteManager;

/**
 * A small square button with the clan crest in the collection log's header,
 * right of the search button: pressing it syncs the whole log
 * ({@link CollectionLogSync}).
 *
 * Left of the title, not in the row on the right: WikiSync and TempleOSRS put
 * their buttons there, and with both on a third one covered the log's title.
 * The title bar is moved to start after ours.
 *
 * Both of those plugins clear the log's custom widgets when it's built, and
 * Temple again when it's turned off, so this one:
 * - is added after theirs (a lower event priority runs later);
 * - puts itself back if one of them deletes it while the log is open;
 * - only deletes widgets itself when every custom widget there is ours.
 */
@Singleton
public class CollectionLogButton
{
	private static final int GAP = 4;

	private final Client client;
	private final ClientThread clientThread;
	private final AccountSession session;
	private final CollectionLogSync sync;
	private final SpriteManager spriteManager;

	@Inject
	CollectionLogButton(Client client, ClientThread clientThread, AccountSession session, CollectionLogSync sync,
		SpriteManager spriteManager)
	{
		this.client = client;
		this.clientThread = clientThread;
		this.session = session;
		this.sync = sync;
		this.spriteManager = spriteManager;
	}

	/** Adds the button if the log is already open, e.g. when the plugin is turned on. */
	public void startUp()
	{
		spriteManager.addSpriteOverrides(CrestButton.Sprites.values());
		clientThread.invokeLater(() -> add(true));
	}

	public void shutDown()
	{
		clientThread.invokeLater(this::remove);
		spriteManager.removeSpriteOverrides(CrestButton.Sprites.values());
	}

	@Subscribe(priority = -1)
	public void onScriptPostFired(ScriptPostFired event)
	{
		if (event.getScriptId() == GameIds.SCRIPT_COLLECTION_SETUP)
		{
			remove();
			add(true);
		}
	}

	/** Re-adds the button if another plugin deleted it while the log is open. */
	@Subscribe
	public void onGameTick(GameTick tick)
	{
		Widget parent = client.getWidget(InterfaceID.Collection.UNIVERSE);
		if (parent != null && !parent.isHidden() && !CrestButton.isOn(parent))
		{
			// The title bar already made room for it when the log was built.
			add(false);
		}
	}

	/** @param makeRoom move the title bar past the button; only once per build of the log */
	private void add(boolean makeRoom)
	{
		// Only for an account the plugin tracks (not on excluded world types).
		if (session.getIdentity() == null)
		{
			return;
		}

		Widget parent = client.getWidget(InterfaceID.Collection.UNIVERSE);
		Widget search = client.getWidget(InterfaceID.Collection.SEARCH_TOGGLE);
		Widget container = client.getWidget(InterfaceID.Collection.INFINITY);
		Widget[] containerChildren = container == null ? null : container.getChildren();
		if (parent == null || search == null || containerChildren == null || containerChildren.length == 0
			|| containerChildren[0] == null)
		{
			return;
		}
		Widget topBar = containerChildren[0];

		// A square the height of the search button, just right of it.
		int size = search.getOriginalHeight();
		int x = search.getOriginalX() + search.getOriginalWidth() + GAP;
		int y = search.getOriginalY();

		// Left-anchored like the search button, so the top-left corner is at x.
		CrestButton.add(parent, x, y, size, search.getXPositionMode(), search.getYPositionMode(),
			"Sync collection log", sync::requestSync);

		// The draggable title bar would otherwise sit over the button and take
		// its clicks. It's left-anchored after the search button: start it
		// after ours instead.
		if (makeRoom && topBar.getXPositionMode() == WidgetPositionMode.ABSOLUTE_LEFT
			&& topBar.getOriginalX() < x + size + GAP)
		{
			int shift = x + size + GAP - topBar.getOriginalX();
			topBar.setOriginalX(topBar.getOriginalX() + shift);
			topBar.setOriginalWidth(topBar.getOriginalWidth() - shift);
			topBar.revalidate();
		}
		parent.revalidate();
	}

	private void remove()
	{
		Widget parent = client.getWidget(InterfaceID.Collection.UNIVERSE);
		if (parent != null)
		{
			CrestButton.remove(parent);
		}
	}
}
