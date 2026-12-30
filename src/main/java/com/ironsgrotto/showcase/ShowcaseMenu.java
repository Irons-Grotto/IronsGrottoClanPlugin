package com.ironsgrotto.showcase;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.ironsgrotto.api.ApiException;
import com.ironsgrotto.api.GrottoApiClient;
import com.ironsgrotto.api.TokenStore;
import com.ironsgrotto.api.model.MemberCard;
import com.ironsgrotto.api.model.Showcase;
import com.ironsgrotto.chat.MemberCardCommands;
import com.ironsgrotto.progress.GameIds;
import com.ironsgrotto.session.AccountIdentity;
import com.ironsgrotto.session.AccountSession;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.MenuAction;
import net.runelite.api.Point;
import net.runelite.api.events.MenuOpened;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.util.ColorUtil;

/**
 * "Add to showcase" and "Remove from showcase" on the right-click menu of an
 * item the member has in their collection log. The picks live on the server,
 * which every client that sees {@code !showcase} asks. They are read when the
 * log opens, at most once a minute; an older server has no route, and then there is no option.
 */
@Slf4j
@Singleton
public class ShowcaseMenu
{
	/** The server refuses more. */
	static final int MAX_ITEMS = 5;
	/** The log is rebuilt on every page, so the picks are not read each time. */
	private static final long REREAD_NANOS = TimeUnit.MINUTES.toNanos(1);

	private final Client client;
	private final AccountSession session;
	private final TokenStore tokens;
	private final GrottoApiClient api;
	private final ItemManager itemManager;
	private final MemberCardCommands commands;

	private volatile Consumer<String> onMessage = message -> { };
	/** Whose {@link #picks} are loaded; null until they are. */
	@Nullable
	private volatile AccountIdentity owner;
	private volatile List<Integer> picks = List.of();
	private volatile boolean saving;
	/** Who the picks were last asked for, and when ({@link System#nanoTime}). */
	@Nullable
	private AccountIdentity askedFor;
	private long askedAt;

	@Inject
	ShowcaseMenu(Client client, AccountSession session, TokenStore tokens, GrottoApiClient api,
		ItemManager itemManager, MemberCardCommands commands)
	{
		this.client = client;
		this.session = session;
		this.tokens = tokens;
		this.api = api;
		this.itemManager = itemManager;
		this.commands = commands;
	}

	/** Called with a line for the member's chat about a change they made. */
	public void setOnMessage(Consumer<String> onMessage)
	{
		this.onMessage = onMessage;
	}

	@Subscribe
	public void onScriptPostFired(ScriptPostFired event)
	{
		AccountIdentity identity = session.getIdentity();
		if (event.getScriptId() != GameIds.SCRIPT_COLLECTION_SETUP || saving || identity == null || !tokens.has(identity))
		{
			return;
		}
		long now = System.nanoTime();
		if (identity.equals(askedFor) && now - askedAt < REREAD_NANOS)
		{
			return;
		}
		askedFor = identity;
		askedAt = now;

		api.getShowcase(identity).whenComplete((showcase, error) ->
		{
			if (showcase == null)
			{
				log.debug("Could not read the showcase", error);
				return;
			}
			keep(identity, showcase);
		});
	}

	@Subscribe
	public void onMenuOpened(MenuOpened event)
	{
		AccountIdentity identity = session.getIdentity();
		if (identity == null || !identity.equals(owner))
		{
			return;
		}

		Point mouse = client.getMouseCanvasPosition();
		Widget item = obtainedItemAt(mouse, InterfaceID.Collection.ITEMS_CONTENTS);
		if (item == null)
		{
			item = obtainedItemAt(mouse, InterfaceID.Collection.SEARCH_RESULTS);
		}
		if (item == null)
		{
			return;
		}

		int itemId = item.getItemId();
		String name = itemManager.getItemComposition(itemId).getName();
		// Just above Cancel, so a left click still does what it always did.
		client.getMenu().createMenuEntry(1)
			.setOption(picks.contains(itemId) ? "Remove from showcase" : "Add to showcase")
			.setTarget(ColorUtil.prependColorTag(name, new java.awt.Color(0xff9040)))
			.setType(MenuAction.RUNELITE)
			.onClick(entry -> toggle(identity, itemId, name));
	}

	/** The item under the mouse, if it is one they have: the log fades the others. */
	@Nullable
	private Widget obtainedItemAt(Point mouse, int containerId)
	{
		Widget container = client.getWidget(containerId);
		if (container == null || container.isHidden() || !contains(container, mouse))
		{
			return null;
		}

		Widget[] children = container.getDynamicChildren();
		if (children == null)
		{
			return null;
		}
		for (Widget child : children)
		{
			if (child != null && !child.isHidden() && child.getItemId() > 0 && child.getOpacity() == 0
				&& contains(child, mouse))
			{
				return child;
			}
		}
		return null;
	}

	private static boolean contains(Widget widget, Point mouse)
	{
		Rectangle bounds = widget.getBounds();
		return bounds != null && bounds.contains(mouse.getX(), mouse.getY());
	}

	private void toggle(AccountIdentity identity, int itemId, String name)
	{
		if (saving)
		{
			onMessage.accept("Your showcase is still saving. Try again.");
			return;
		}

		List<Integer> next = toggled(picks, itemId);
		if (next.size() > MAX_ITEMS)
		{
			onMessage.accept("Your showcase is full. Remove an item first.");
			return;
		}

		JsonArray itemIds = new JsonArray();
		next.forEach(itemIds::add);
		JsonObject body = new JsonObject();
		body.add("itemIds", itemIds);

		saving = true;
		api.putShowcase(identity, body).whenComplete((showcase, error) ->
		{
			saving = false;
			if (error != null || showcase == null)
			{
				log.warn("Could not save the showcase", error);
				onMessage.accept(failureMessage(error));
				return;
			}
			keep(identity, showcase);
			// Their own !showcase would show the old one for a minute.
			commands.forgetCards();
			onMessage.accept(savedMessage(name, next.contains(itemId), next.size()));
		});
	}

	private void keep(AccountIdentity identity, Showcase showcase)
	{
		// Their rarest items are not picks: the first one added starts the list.
		picks = showcase.isPicked()
			? showcase.getItems().stream().map(MemberCard.Item::getItemId).collect(Collectors.toUnmodifiableList())
			: List.of();
		owner = identity;
	}

	static List<Integer> toggled(List<Integer> picks, Integer itemId)
	{
		List<Integer> next = new ArrayList<>(picks);
		if (!next.remove(itemId))
		{
			next.add(itemId);
		}
		return next;
	}

	static String savedMessage(String name, boolean added, int count)
	{
		if (count == 0)
		{
			return "Your showcase is empty, so it shows your rarest items.";
		}
		return (added ? "Added " + name + " to" : "Removed " + name + " from") + " your showcase ("
			+ count + "/" + MAX_ITEMS + ").";
	}

	static String failureMessage(@Nullable Throwable error)
	{
		Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
		if (cause instanceof ApiException)
		{
			int status = ((ApiException) cause).getStatus();
			// The server words these for the member: not in their log, not a member, too often, outdated plugin.
			if ((status == 400 || status == 403 || status == 429 || status == 426) && cause.getMessage() != null)
			{
				return cause.getMessage();
			}
		}
		return "Couldn't save your showcase. Try again.";
	}
}
