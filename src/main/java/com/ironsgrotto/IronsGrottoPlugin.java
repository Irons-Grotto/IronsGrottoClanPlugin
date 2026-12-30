package com.ironsgrotto;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.inject.Provides;
import com.ironsgrotto.api.ApiException;
import com.ironsgrotto.api.GrottoApiClient;
import com.ironsgrotto.api.TokenStore;
import com.ironsgrotto.character.CharacterButton;
import com.ironsgrotto.character.CharacterSync;
import com.ironsgrotto.showcase.ShowcaseMenu;
import com.ironsgrotto.chat.BroadcastPoller;
import com.ironsgrotto.chat.EventsCommand;
import com.ironsgrotto.chat.MemberCardCommands;
import com.ironsgrotto.api.model.MeResponse;
import com.ironsgrotto.api.model.PluginPolicy;
import com.ironsgrotto.api.model.Registration;
import com.ironsgrotto.ledger.LedgerRecorder;
import com.ironsgrotto.outbox.Outbox;
import com.ironsgrotto.outbox.OutboxEntry;
import com.ironsgrotto.outbox.OutboxStore;
import com.ironsgrotto.progress.CollectionLogButton;
import com.ironsgrotto.progress.CollectionLogSync;
import com.ironsgrotto.progress.ProgressCollector;
import com.ironsgrotto.progress.ProgressSync;
import com.ironsgrotto.progress.ProgressUploader;
import com.ironsgrotto.session.AccountIdentity;
import com.ironsgrotto.session.AccountSession;
import com.ironsgrotto.tracker.ChatEventTracker;
import com.ironsgrotto.tracker.LootEventTracker;
import com.ironsgrotto.ui.ClanEventOverlay;
import com.ironsgrotto.ui.CollapsibleSection;
import com.ironsgrotto.ui.GrottoPanel;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.client.chat.ChatColorType;
import net.runelite.client.chat.ChatMessageBuilder;
import net.runelite.client.chat.ChatMessageManager;
import net.runelite.client.chat.QueuedMessage;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.PluginChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.loottracker.LootTrackerPlugin;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.Text;

@Slf4j
@PluginDescriptor(
	name = "Irons Grotto Clan",
	internalName = "irons-grotto",
	legacyDataDirectory = "irons-grotto",
	description = "Irons Grotto clan rank, SOTW/BOTW standings and event tracking",
	tags = {"clan", "irons grotto", "rank", "bingo", "events"}
)
public class IronsGrottoPlugin extends Plugin
{
	private static final String EVENTS_PATH = GrottoApiClient.API_PREFIX + "/events";
	private static final long FLUSH_INTERVAL_SECONDS = 5;
	private static final long REFRESH_CHECK_SECONDS = 30;
	/**
	 * The message of the day's text: the blue from the clan logo (the site's
	 * {@code --ig-tertiary}). The logo's green and teal vanish on the opaque
	 * chat box and its indigo on the transparent one; this blue reads on both.
	 */
	private static final Color MOTD_COLOUR = new Color(0x2F8FE0);
	/** Standings asked for: enough for the tallest overlay. The panel shows five. */
	private static final int EVENT_STANDINGS = 25;
	/** How often the overlay's standings refresh; the server caches Temple for 3 minutes. */
	private static final long OVERLAY_REFRESH_MS = TimeUnit.MINUTES.toMillis(3);

	@Inject
	private IronsGrottoConfig config;

	@Inject
	private AccountSession session;

	@Inject
	private MemberCardCommands memberCardCommands;

	@Inject
	private EventsCommand eventsCommand;

	@Inject
	private BroadcastPoller broadcastPoller;

	@Inject
	private GrottoApiClient api;

	@Inject
	private TokenStore tokens;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private ItemManager itemManager;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private ConfigManager configManager;

	@Inject
	private ClanEventOverlay eventOverlay;

	@Inject
	private ChatMessageManager chatMessageManager;

	@Inject
	private SyncExecutor executor;

	@Inject
	private Gson gson;

	@Inject
	private EventBus eventBus;

	@Inject
	private LedgerRecorder recorder;

	@Inject
	private ChatEventTracker chatTracker;

	@Inject
	private LootEventTracker lootTracker;



	@Inject
	private ProgressSync progressSync;

	@Inject
	private ProgressUploader progressUploader;

	@Inject
	private ProgressCollector progressCollector;

	@Inject
	private CollectionLogSync collectionLogSync;

	@Inject
	private CollectionLogButton collectionLogButton;

	@Inject
	private CharacterSync characterSync;

	@Inject
	private CharacterButton characterButton;

	@Inject
	private ShowcaseMenu showcaseMenu;


	private GrottoPanel panel;
	private NavigationButton navButton;
	private Outbox outbox;
	private ScheduledFuture<?> flushTask;
	private ScheduledFuture<?> refreshTask;

	private volatile PluginPolicy policy = new PluginPolicy();
	private volatile long lastRefreshAt;
	private volatile long lastEventsAt;
	/** The account the message of the day was shown to this login; cleared at logout. */
	private volatile String motdShownTo;
	/** Names the site said are registered, this session. */
	private final Map<String, Registration> registrations = new java.util.concurrent.ConcurrentHashMap<>();

	@Provides
	IronsGrottoConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(IronsGrottoConfig.class);
	}

	@Override
	protected void startUp() throws IOException
	{
		executor.start();
		panel = new GrottoPanel(this::siteUrl, itemManager, new CollapsibleSection.Store()
		{
			// Hidden config keys, not settings: which panel blocks are folded.
			@Override
			public boolean isCollapsed(String id)
			{
				return Boolean.TRUE.equals(configManager.getConfiguration(IronsGrottoConfig.GROUP, "collapsed." + id, Boolean.class));
			}

			@Override
			public void setCollapsed(String id, boolean collapsed)
			{
				configManager.setConfiguration(IronsGrottoConfig.GROUP, "collapsed." + id, collapsed);
			}
		});
		panel.setOnTokenEntered(this::checkToken);
		panel.setOnHideUnlock(this::hideUnlock);
		tokens.open(getPluginDirectory().join("tokens.json"), gson);
		tokens.setOnCleared(this::tokenRejected);
		BufferedImage icon = ImageUtil.loadImageResource(getClass(), "panel_icon.png");
		navButton = NavigationButton.builder()
			.tooltip("Irons Grotto")
			.icon(icon)
			.priority(7)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);
		overlayManager.add(eventOverlay);

		OutboxStore store = new OutboxStore(getPluginDirectory().join("outbox.json"), gson);
		outbox = new Outbox(this::sendEvents, store, Clock.systemUTC(), this::chat);

		recorder.attach(outbox, entry ->
		{
			panel.addRecentEvent(entry);
			panel.setPendingCount(outbox.size());
		});
		eventBus.register(chatTracker);
		eventBus.register(lootTracker);
		eventBus.register(progressSync);
		eventBus.register(collectionLogSync);
		eventBus.register(collectionLogButton);
		eventBus.register(characterSync);
		eventBus.register(characterButton);
		eventBus.register(showcaseMenu);
		collectionLogSync.setOnMessage(this::say);
		collectionLogButton.startUp();
		characterSync.setOnMessage(this::say);
		showcaseMenu.setOnMessage(this::say);
		characterButton.startUp();
		memberCardCommands.startUp();
		eventsCommand.startUp();

		progressUploader.setOnSynced(result ->
		{
			// Points may have moved; show the new standing.
			refresh();
		});

		flushTask = executor.scheduleWithFixedDelay(this::flushOutbox, FLUSH_INTERVAL_SECONDS, FLUSH_INTERVAL_SECONDS, TimeUnit.SECONDS);
		refreshTask = executor.scheduleWithFixedDelay(this::refreshIfStale, REFRESH_CHECK_SECONDS, REFRESH_CHECK_SECONDS, TimeUnit.SECONDS);

		panel.showLootTrackerOff(!progressCollector.isLootTrackerEnabled());

		// Enabling the plugin while already logged in: the next game tick picks
		// the account up and refreshes.
		refreshPanelState();
	}

	@Override
	protected void shutDown()
	{
		eventBus.unregister(chatTracker);
		eventBus.unregister(lootTracker);
		eventBus.unregister(progressSync);
		eventBus.unregister(collectionLogSync);
		eventBus.unregister(collectionLogButton);
		eventBus.unregister(characterSync);
		eventBus.unregister(characterButton);
		eventBus.unregister(showcaseMenu);
		collectionLogButton.shutDown();
		characterButton.shutDown();
		memberCardCommands.shutDown();
		eventsCommand.shutDown();
		recorder.detach();
		clientToolbar.removeNavigation(navButton);
		overlayManager.remove(eventOverlay);
		eventOverlay.setStatus(null);
		if (flushTask != null)
		{
			flushTask.cancel(false);
		}
		if (refreshTask != null)
		{
			refreshTask.cancel(false);
		}
		session.clear();
		executor.stop();
		panel = null;
		outbox = null;
	}

	@Subscribe
	public void onGameTick(GameTick tick)
	{
		if (session.poll())
		{
			refresh();
		}
		broadcastPoller.tick(policy.getBroadcastPollSeconds());
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		GameState state = event.getGameState();
		if (state == GameState.LOGIN_SCREEN || state == GameState.HOPPING)
		{
			if (session.clear() && state == GameState.LOGIN_SCREEN)
			{
				panel.showLoggedOut();
				eventOverlay.setStatus(null);
				// The next login shows the message of the day again.
				motdShownTo = null;
			}
		}
	}

	@Subscribe
	public void onPluginChanged(PluginChanged event)
	{
		GrottoPanel current = panel;
		if (event.getPlugin() instanceof LootTrackerPlugin && current != null)
		{
			current.showLootTrackerOff(!progressCollector.isLootTrackerEnabled());
		}
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!IronsGrottoConfig.GROUP.equals(event.getGroup()))
		{
			return;
		}


		if ("showEventOverlay".equals(event.getKey()) && config.showEventOverlay())
		{
			AccountIdentity identity = session.getIdentity();
			if (identity != null && tokens.has(identity))
			{
				refreshEvents(identity);
			}
		}

		if ("apiBaseUrl".equals(event.getKey()))
		{
			// Everything learned from the old server is about the old server.
			// Requests already read the setting each time; the panel's links
			// do too. Only these remembered answers need forgetting.
			registrations.clear();
			policy = new PluginPolicy();
			outbox.resume();
			refresh();
		}
	}

	/**
	 * A token pasted into the panel, for the account logged in now. Tried
	 * with the server first and saved only if it is accepted, which also
	 * binds it to this account.
	 */
	private void checkToken(String token)
	{
		AccountIdentity identity = session.getIdentity();
		if (identity == null)
		{
			return;
		}

		api.checkToken(identity, token)
			.thenAccept(me ->
			{
				tokens.set(identity, token);
				// Anything waiting for a token goes now.
				outbox.resume();
				refresh();
			})
			.exceptionally(error ->
			{
				Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
				panel.showNoToken(identity.getRsn(), tokenCheckMessage(cause));
				return null;
			});
	}

	private static String tokenCheckMessage(Throwable cause)
	{
		if (cause instanceof ApiException && ((ApiException) cause).isUnauthorized())
		{
			return "Token not accepted. Check it's copied in full, or get a new one.";
		}
		return cause.getMessage() != null ? cause.getMessage() : "Can't reach the Irons Grotto server.";
	}

	/**
	 * Whether a token-less account is on the site, so the panel sends it to
	 * the right place. Asked once per name per session; a failed lookup
	 * leaves the default ("Get a token") in place.
	 */
	private void lookUpRegistration(String rsn)
	{
		Registration known = registrations.get(rsn);
		if (known != null)
		{
			panel.showTokenSource(rsn, known.sendsToJoin(), known.getLinks());
			return;
		}

		api.checkRegistration(rsn)
			.thenAccept(registration ->
			{
				// Only a "yes" is kept: a new member who joins mid-session is
				// asked again next time and sent to "Get a token".
				if (registration.isRegistered())
				{
					registrations.put(rsn, registration);
				}
				panel.showTokenSource(rsn, registration.sendsToJoin(), registration.getLinks());
			})
			.exceptionally(error ->
			{
				log.debug("Could not check whether {} is registered", rsn, error);
				return null;
			});
	}

	/** The server will never take this account's token; ask for another. */
	private void tokenRejected(AccountIdentity account, String reason)
	{
		chat(reason);
		if (account.equals(session.getIdentity()))
		{
			panel.showNoToken(account.getRsn(), reason);
			lookUpRegistration(account.getRsn());
		}
	}

	public PluginPolicy getPolicy()
	{
		return policy;
	}

	private void refresh()
	{
		lastRefreshAt = System.currentTimeMillis();

		AccountIdentity identity = refreshPanelState();
		if (identity == null)
		{
			return;
		}

		api.getMe(identity)
			.thenAccept(me ->
			{
				policy = me.getPolicy() != null ? me.getPolicy() : new PluginPolicy();
				panel.showMe(me);
				showMotdOnce(identity, me.getMotd());
			})
			.exceptionally(this::handleRefreshError);

		refreshEvents(identity);

		refreshUpgradePath(identity);

		// An older server has no news (404): the section stays hidden.
		api.getNews(identity)
			.thenAccept(news -> panel.showNews(news))
			.exceptionally(error ->
			{
				log.debug("Could not load clan news", error);
				panel.showNews(null);
				return null;
			});

		// An older server has no top loots (404): the section stays hidden.
		api.getTopLoot(identity)
			.thenAccept(loots -> panel.showTopLoots(loots))
			.exceptionally(error ->
			{
				log.debug("Could not load top loots", error);
				panel.showTopLoots(null);
				return null;
			});

		// An older server has no winners (404): the section stays hidden.
		api.getEventWinners(identity)
			.thenAccept(winners -> panel.showEventWinners(winners))
			.exceptionally(error ->
			{
				log.debug("Could not load event winners", error);
				panel.showEventWinners(null);
				return null;
			});
	}

	/** SOTW/BOTW standings for the panel and the overlay. */
	private void refreshEvents(AccountIdentity identity)
	{
		lastEventsAt = System.currentTimeMillis();
		api.getClanEvents(identity, EVENT_STANDINGS)
			.thenAccept(events ->
			{
				panel.showEvents(events);
				eventOverlay.setStatus(events);
			})
			.exceptionally(error ->
			{
				// The overlay keeps the last standings it had.
				log.debug("Could not load clan events", error);
				return null;
			});
	}

	private void refreshUpgradePath(AccountIdentity identity)
	{
		// Non-members get null; an older server 404s. Either way, no section.
		api.getUpgradePath(identity)
			.thenAccept(path -> panel.showUpgradePath(path))
			.exceptionally(error ->
			{
				log.debug("Could not load next unlocks", error);
				panel.showUpgradePath(null);
				return null;
			});
	}

	/**
	 * Saves a next unlock the member took off their list, then reloads the
	 * list so it refills past the items the server already sent. The panel has
	 * already dropped it. If this fails (or the server is older, a 404) it is
	 * back on the next refresh, which is honest: it was not saved.
	 */
	private void hideUnlock(String itemName)
	{
		AccountIdentity identity = session.getIdentity();
		if (identity == null || !tokens.has(identity))
		{
			log.info("Not saving hidden next unlock {}: no linked account", itemName);
			return;
		}
		api.hideUpgradeItem(identity, itemName)
			.thenRun(() -> refreshUpgradePath(identity))
			.exceptionally(error ->
			{
				log.warn("Could not hide next unlock {}", itemName, error);
				return null;
			});
	}

	/** Shows the logged-out or unlinked state, and returns who to load data for. */
	private AccountIdentity refreshPanelState()
	{
		AccountIdentity identity = session.getIdentity();
		if (identity == null)
		{
			panel.showLoggedOut();
			return null;
		}
		if (!tokens.has(identity))
		{
			panel.showNoToken(identity.getRsn(), null);
			lookUpRegistration(identity.getRsn());
			return null;
		}
		return identity;
	}

	private Void handleRefreshError(Throwable error)
	{
		Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;

		if (cause instanceof ApiException && ((ApiException) cause).isTokenDead())
		{
			// Already handled: the token is gone and the panel asks for another.
			return null;
		}

		if (cause instanceof ApiException && ((ApiException) cause).isUpgradeRequired())
		{
			// Nothing recorded is lost: the outbox waits for the update.
			panel.showError(cause.getMessage());
		}
		else
		{
			panel.showError(cause.getMessage() != null ? cause.getMessage() : "Can't reach the Irons Grotto server.");
		}

		if (config.debug())
		{
			chat("Refresh failed: " + cause.getMessage());
		}
		return null;
	}

	private void refreshIfStale()
	{
		long intervalMs = TimeUnit.SECONDS.toMillis(Math.max(60, policy.getPanelRefreshSeconds()));
		AccountIdentity identity = session.getIdentity();
		long now = System.currentTimeMillis();
		if (identity != null && now - lastRefreshAt >= intervalMs)
		{
			refresh();
		}
		else if (identity != null && config.showEventOverlay() && tokens.has(identity)
			&& now - lastEventsAt >= OVERLAY_REFRESH_MS)
		{
			// The overlay is on screen while playing, so its standings refresh
			// more often than the panel's.
			refreshEvents(identity);
		}
	}

	private void flushOutbox()
	{
		Outbox current = outbox;
		if (current == null)
		{
			return;
		}

		try
		{
			current.flush();
			progressUploader.flush();
		}
		catch (RuntimeException e)
		{
			// A scheduled task that throws is never run again.
			log.warn("Irons Grotto outbox flush failed", e);
		}

		GrottoPanel currentPanel = panel;
		if (currentPanel != null)
		{
			currentPanel.setPendingCount(current.size());
		}
	}

	private Outbox.SendResult sendEvents(AccountIdentity account, List<OutboxEntry> batch) throws ApiException
	{
		EventsResponse response = api.postBlocking(EVENTS_PATH, account, new EventsRequest(batch), EventsResponse.class);

		if (config.debug())
		{
			chat("Sent " + batch.size() + " events, " + response.getAccepted().size() + " accepted");
		}

		return new Outbox.SendResult(response.getAccepted(), response.getRejected(), response.getMessages());
	}

	private void chat(String message)
	{
		if (!config.chatFeedback() && !config.debug())
		{
			return;
		}
		say(message);
	}

	/**
	 * The message of the day, once per login per account: the first refresh
	 * after logging in shows it, a world hop does not. Tags are stripped, so
	 * whatever the server sends is shown as plain text.
	 */
	private void showMotdOnce(AccountIdentity identity, MeResponse.Motd motd)
	{
		if (motd == null || motd.getMessage() == null || !config.showMotd()
			|| identity.getAccountHash().equals(motdShownTo))
		{
			return;
		}
		motdShownTo = identity.getAccountHash();

		String formatted = new ChatMessageBuilder()
			.append(ChatColorType.NORMAL)
			.append("[Irons Grotto] ")
			// append(Color, text): plain append escapes tags, so a <col> tag
			// built by hand shows up as text in the chat box.
			.append(MOTD_COLOUR, Text.removeTags(motd.getMessage()))
			.build();

		chatMessageManager.queue(QueuedMessage.builder()
			.type(ChatMessageType.GAMEMESSAGE)
			.runeLiteFormattedMessage(formatted)
			.build());
	}

	/** A chat line the member asked for (a button they pressed), whatever the chat setting. */
	private void say(String message)
	{
		String formatted = new ChatMessageBuilder()
			.append("[Irons Grotto] ")
			.append(message)
			.build();

		chatMessageManager.queue(QueuedMessage.builder()
			.type(ChatMessageType.GAMEMESSAGE)
			.runeLiteFormattedMessage(formatted)
			.build());
	}

	private String siteUrl()
	{
		return config.apiBaseUrl().replaceAll("/+$", "");
	}

	/** Body of {@code POST /api/plugin/events}; the account travels in headers. */
	@Data
	static class EventsRequest
	{
		private final List<EventDto> events;

		EventsRequest(List<OutboxEntry> batch)
		{
			this.events = new ArrayList<>();
			for (OutboxEntry entry : batch)
			{
				events.add(new EventDto(entry.getId(), entry.getType(), entry.getOccurredAt(), entry.getPayload()));
			}
		}
	}

	@Data
	static class EventDto
	{
		private final String id;
		private final String type;
		private final String occurredAt;
		private final JsonObject payload;
	}

	@Data
	static class EventsResponse
	{
		private Set<String> accepted = new HashSet<>();
		private Map<String, String> rejected = new HashMap<>();
		private List<String> messages = new ArrayList<>();
	}
}
