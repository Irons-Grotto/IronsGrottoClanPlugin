package com.ironsgrotto.ui;

import com.ironsgrotto.api.model.ClanEventStatus;
import com.ironsgrotto.api.model.ClanNews;
import com.ironsgrotto.api.model.EventWinner;
import com.ironsgrotto.api.model.MeResponse;
import com.ironsgrotto.api.model.MemberStatus;
import com.ironsgrotto.api.model.TopLoot;
import com.ironsgrotto.api.model.UpgradePath;
import com.ironsgrotto.ledger.LedgerEventType;
import com.ironsgrotto.outbox.OutboxEntry;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Cursor;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.BasicStroke;
import java.awt.image.BufferedImage;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.annotation.Nullable;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPasswordField;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.border.EmptyBorder;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.LinkBrowser;
import okhttp3.HttpUrl;

/**
 * The sidebar: who you are in the clan, how close the next rank is, and the
 * SOTW/BOTW running now.
 *
 * Every public method may be called from any thread; each hops onto the Swing
 * thread itself.
 */
public class GrottoPanel extends PluginPanel
{
	private static final Color ACCENT = new Color(76, 175, 120);
	private static final NumberFormat NUMBERS = NumberFormat.getIntegerInstance();

	private final JLabel statusLabel = new JLabel();
	private final JLabel lootTrackerLabel = wrapped(
		"Turn on RuneLite's Loot Tracker plugin. Raid, clue and chest loot is only recorded with it on.");
	private final CollapsibleSection accountSection;
	private final CollapsibleSection eventSection;
	private final CollapsibleSection topLootSection;
	private final CollapsibleSection newsSection;
	private final CollapsibleSection unlocksSection;
	private final CollapsibleSection activitySection;
	/** Dashboard and Discord, on their own row at the bottom. */
	private final JPanel linksRow = new JPanel(new GridLayout(1, 0, 4, 0));
	private final JLabel pendingLabel = new JLabel();

	{
		pendingLabel.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		pendingLabel.setFont(FontManager.getRunescapeSmallFont());
	}
	private final Deque<OutboxEntry> recent = new ArrayDeque<>();
	private final ItemManager itemManager;
	/** Read on every use, so a changed Server URL setting applies at once. */
	private final Supplier<String> siteUrl;
	/** The token prompt's explanation and link, swapped once we know if the account is registered. */
	private final JPanel tokenIntro = inline();
	private final JPanel tokenLink = inline();
	@Nullable
	private String tokenPromptRsn;
	private volatile Consumer<String> onTokenEntered = token -> { };
	private volatile Consumer<String> onHideUnlock = item -> { };
	/** The next unlocks on screen, less any hidden since. EDT only. */
	@Nullable
	private UpgradePath upgradePath;
	/**
	 * Hidden since login. Kept out of any list until the server's own list
	 * leaves them out, so hiding two quickly can't bring the first back. EDT only.
	 */
	private final Set<String> hiddenUnlocks = new HashSet<>();

	private static final int RECENT_LIMIT = 10;
	private static final int PANEL_STANDINGS = 5;
	/** Drops shown in the panel; the server sends more. */
	private static final int TOP_LOOT_ROWS = 5;
	private static final int ITEM_COLUMNS = 5;
	/** Next unlocks shown; the server sends more. */
	private static final int UNLOCK_ROWS = 5;
	private static final int UNLOCK_ICON = 20;
	private static final Color REMOVE_RED = new Color(224, 60, 60);
	/** The font has no glyph for it, so the X is drawn. */
	private static final Icon REMOVE_ICON = removeIcon();
	/** News lines shown; the server sends more. */
	private static final int NEWS_ROWS = 8;
	/**
	 * Room for a news line's text and time: the panel less its border (10 a
	 * side), the section's (8 a side), the dot and the two gaps.
	 */
	private static final int NEWS_TEXT_WIDTH = PluginPanel.PANEL_WIDTH - 20 - 16 - 6 - 10;
	private static final int EVENT_TEXT_WIDTH = PluginPanel.PANEL_WIDTH - 20 - 16;
	/** The drop whose items are showing; one at a time. */
	@Nullable
	private String openLootId;
	private List<TopLoot> topLoots = java.util.Collections.emptyList();
	/** Null until the server has answered, and again once logged out. */
	@Nullable
	private ClanEventStatus clanEvents;
	private List<EventWinner> eventWinners = java.util.Collections.emptyList();
	/** Quiet time after the last keystroke before a token is checked. */
	private static final int TOKEN_SETTLE_MS = 400;
	private static final Pattern TOKEN_SHAPE = Pattern.compile("^igp_[A-Za-z0-9_-]{43}$");

	/**
	 * @param siteUrl  the Irons Grotto site as currently configured, e.g. https://ironsgrotto.xyz
	 * @param sections remembers which blocks the member folded away
	 */
	public GrottoPanel(Supplier<String> siteUrl, ItemManager itemManager, CollapsibleSection.Store sections)
	{
		this.itemManager = itemManager;
		this.siteUrl = siteUrl;
		this.accountSection = new CollapsibleSection("account", sections);
		this.eventSection = new CollapsibleSection("event", sections);
		this.topLootSection = new CollapsibleSection("topLoot", sections);
		this.newsSection = new CollapsibleSection("news", sections);
		this.unlocksSection = new CollapsibleSection("unlocks", sections);
		this.activitySection = new CollapsibleSection("activity", sections);

		setLayout(new BorderLayout());
		setBorder(new EmptyBorder(10, 10, 10, 10));

		JPanel content = new JPanel();
		content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));

		JLabel title = new JLabel("Irons Grotto");
		title.setFont(FontManager.getRunescapeBoldFont());
		title.setForeground(Color.WHITE);
		title.setAlignmentX(Component.LEFT_ALIGNMENT);
		content.add(title);
		content.add(Box.createVerticalStrut(6));

		statusLabel.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		statusLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
		content.add(statusLabel);
		content.add(Box.createVerticalStrut(8));

		lootTrackerLabel.setForeground(ColorScheme.PROGRESS_ERROR_COLOR);
		lootTrackerLabel.setBorder(new EmptyBorder(0, 0, 8, 0));
		lootTrackerLabel.setVisible(false);
		content.add(lootTrackerLabel);

		content.add(accountSection);
		content.add(Box.createVerticalStrut(8));
		content.add(eventSection);
		content.add(Box.createVerticalStrut(8));
		content.add(topLootSection);
		content.add(Box.createVerticalStrut(8));
		content.add(unlocksSection);
		content.add(Box.createVerticalStrut(8));
		content.add(newsSection);
		content.add(Box.createVerticalStrut(8));
		content.add(activitySection);
		content.add(Box.createVerticalStrut(8));

		// No buttons and no "all good" status: the plugin syncs by itself, and
		// the panel only speaks up when the member has something to do.
		pendingLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
		content.add(pendingLabel);
		content.add(Box.createVerticalStrut(8));

		linksRow.setOpaque(false);
		linksRow.setAlignmentX(Component.LEFT_ALIGNMENT);
		linksRow.setVisible(false);
		content.add(linksRow);

		add(content, BorderLayout.NORTH);

		renderRecent();
		showLoggedOut();
		setPendingCount(0);
	}

	public void showLoggedOut()
	{
		onEdt(() ->
		{
			status("Log in to see your progress.");
			accountSection.setVisible(false);
			clanEvents = null;
			hiddenUnlocks.clear();
			eventSection.setVisible(false);
			topLootSection.setVisible(false);
			newsSection.setVisible(false);
			unlocksSection.setVisible(false);
			linksRow.setVisible(false);
		});
	}

	/** Warns while RuneLite's Loot Tracker is off: chest and activity loot only arrives through it. */
	public void showLootTrackerOff(boolean off)
	{
		onEdt(() ->
		{
			lootTrackerLabel.setVisible(off);
			revalidateAll();
		});
	}

	/** Called with the name of a next unlock the member took off their list. */
	public void setOnHideUnlock(Consumer<String> onHideUnlock)
	{
		this.onHideUnlock = onHideUnlock;
	}

	/** Called with a token the member pasted into the panel. */
	public void setOnTokenEntered(Consumer<String> onTokenEntered)
	{
		this.onTokenEntered = onTokenEntered;
	}

	/**
	 * Asks for the logged-in account's token. Tokens are per account, so this
	 * names the account it is for.
	 *
	 * @param problem why the last token was dropped, or null
	 */
	public void showNoToken(String rsn, @Nullable String problem)
	{
		onEdt(() ->
		{
			status(problem == null ? "" : "<html>" + escape(problem) + "</html>");
			accountSection.clear("Connect " + rsn);
			// Asking the member to act: never folded away.
			accountSection.setPinnedOpen(true);
			tokenPromptRsn = rsn;
			fillTokenHelp(rsn, false);
			accountSection.body().add(tokenIntro);
			accountSection.body().add(Box.createVerticalStrut(6));

			// No save button: a complete token is checked with the server as
			// soon as it is pasted, and saved only if the server takes it.
			JPasswordField field = new JPasswordField();
			field.setAlignmentX(Component.LEFT_ALIGNMENT);
			field.setMaximumSize(new Dimension(PluginPanel.PANEL_WIDTH, field.getPreferredSize().height));
			Timer settle = new Timer(TOKEN_SETTLE_MS, e ->
			{
				String token = new String(field.getPassword()).trim();
				if (looksLikeToken(token))
				{
					field.setEnabled(false);
					status("Checking token…");
					onTokenEntered.accept(token);
				}
			});
			settle.setRepeats(false);
			field.getDocument().addDocumentListener(new DocumentListener()
			{
				@Override
				public void insertUpdate(DocumentEvent e)
				{
					settle.restart();
				}

				@Override
				public void removeUpdate(DocumentEvent e)
				{
					settle.restart();
				}

				@Override
				public void changedUpdate(DocumentEvent e)
				{
				}
			});

			accountSection.body().add(field);
			accountSection.body().add(Box.createVerticalStrut(6));
			accountSection.body().add(tokenLink);
			accountSection.setVisible(true);
			clanEvents = null;
			eventSection.setVisible(false);
			topLootSection.setVisible(false);
			newsSection.setVisible(false);
			unlocksSection.setVisible(false);
			linksRow.setVisible(false);
			revalidateAll();
		});
	}

	/**
	 * Points the token prompt at the right place once the server has said
	 * where this account gets its token: a new account joins first when
	 * {@code /join} makes the token; otherwise {@code /plugin} makes one.
	 */
	public void showTokenSource(String rsn, boolean sendToJoin, @Nullable MeResponse.Links links)
	{
		onEdt(() ->
		{
			if (rsn.equals(tokenPromptRsn))
			{
				fillTokenHelp(rsn, sendToJoin);
				fillLinks(links, false);
				revalidateAll();
			}
		});
	}

	private void fillTokenHelp(String rsn, boolean sendToJoin)
	{
		tokenIntro.removeAll();
		tokenLink.removeAll();
		if (sendToJoin)
		{
			tokenIntro.add(pitch());
			tokenIntro.add(Box.createVerticalStrut(6));
			tokenIntro.add(wrapped(rsn + " isn't in Irons Grotto yet. Join to get a token, then paste it here."));
			tokenLink.add(linkButton("Join Irons Grotto", siteUrl.get() + "/join"));
		}
		else
		{
			tokenIntro.add(wrapped("Get a token for this account and paste it here."));
			tokenLink.add(linkButton("Get a token", tokenUrlFor(siteUrl.get() + "/plugin", rsn)));
		}
	}

	/**
	 * A whole token rather than part of one being typed: the prefix and the
	 * full length of the random part. Only then is it worth asking the server.
	 */
	static boolean looksLikeToken(String text)
	{
		return TOKEN_SHAPE.matcher(text).matches();
	}

	/** The token page, naming the account so the new token is labelled with it. */
	static String tokenUrlFor(String tokenUrl, String rsn)
	{
		HttpUrl url = HttpUrl.parse(tokenUrl);
		if (url == null)
		{
			return tokenUrl;
		}
		return url.newBuilder().addQueryParameter("name", rsn).build().toString();
	}

	public void showError(String message)
	{
		onEdt(() -> status("<html>" + escape(message) + "</html>"));
	}

	public void showMe(MeResponse me)
	{
		onEdt(() ->
		{
			accountSection.clear(me.getRsn());
			tokenPromptRsn = null;
			MemberStatus member = me.getMember();

			status("");

			if (member == null)
			{
				accountSection.body().add(pitch());
				accountSection.body().add(Box.createVerticalStrut(6));
				accountSection.body().add(small("Not a clan member yet."));
				if (me.getJoinUrl() != null)
				{
					accountSection.body().add(Box.createVerticalStrut(6));
					// Linked but not joined yet. With the plugin steps on /join
					// they're partway through it; without, it's a plain sign-up.
					boolean partway = !Boolean.FALSE.equals(me.getPluginOnboarding());
					accountSection.body().add(linkButton(partway ? "Continue" : "Join Irons Grotto", me.getJoinUrl()));
				}
			}
			else
			{
				accountSection.body().add(row("Rank", member.getRank()));
				accountSection.body().add(row("Points", NUMBERS.format(Math.floor(member.getPoints()))));
				accountSection.body().add(Box.createVerticalStrut(4));
				accountSection.body().add(rankProgress(member));
			}

			fillLinks(me.getLinks(), member != null);

			accountSection.setVisible(true);
			revalidateAll();
		});
	}

	public void showEvents(ClanEventStatus events)
	{
		onEdt(() ->
		{
			clanEvents = events;
			renderEvents();
		});
	}

	private void renderEvents()
	{
		// Winners can land first; the event block is drawn once events are in.
		ClanEventStatus events = clanEvents;
		if (events == null)
		{
			return;
		}

		eventSection.clear("");
		ClanEventStatus.ActiveEvent active = events.getActive();

		if (active != null)
		{
			eventSection.setTitle(shortType(active.getType()) + ": " + active.getMetricName());
			eventSection.body().add(small(timeLeft("Ends", active.getEndsAt())));
			eventSection.body().add(Box.createVerticalStrut(4));

			List<ClanEventStatus.Standing> standings = active.getStandings();
			if (active.isStandingsUnavailable())
			{
				eventSection.body().add(small("Standings unavailable"));
			}
			else if (standings.isEmpty())
			{
				eventSection.body().add(small("No gains yet"));
			}
			else
			{
				// The overlay asks for more rows; the panel keeps its top five.
				for (ClanEventStatus.Standing standing : standings.subList(0, Math.min(PANEL_STANDINGS, standings.size())))
				{
					JPanel line = row(standing.getPosition() + ". " + standing.getPlayerName(),
						NUMBERS.format(standing.getGained()) + " " + gainUnit(active.getType()));
					if (standing.getPosition() == 1)
					{
						line.getComponent(0).setForeground(ACCENT);
					}
					eventSection.body().add(line);
				}
			}
		}
		ClanEventStatus.EventSummary next = events.getNext();
		if (next != null)
		{
			String upcoming = "Upcoming " + shortType(next.getType()) + ": " + next.getMetricName();
			if (active != null)
			{
				eventSection.body().add(Box.createVerticalStrut(4));
				eventSection.body().add(small(upcoming));
			}
			else
			{
				eventSection.setTitle(upcoming);
				eventSection.body().add(small(timeLeft("Starts", next.getStartsAt())));
			}
		}

		List<String> winnerLines = lastWinnerLines(eventWinners);

		// Nothing to say: no section, rather than one saying so.
		if (active == null && next == null && winnerLines.isEmpty())
		{
			eventSection.setVisible(false);
			revalidateAll();
			return;
		}

		if (active == null && next == null)
		{
			eventSection.setTitle("Event winners");
		}
		else if (!winnerLines.isEmpty())
		{
			eventSection.body().add(divider());
			JLabel caption = small("Previous winners");
			caption.setForeground(Color.WHITE);
			eventSection.body().add(caption);
		}
		for (String line : winnerLines)
		{
			// A long name and a long boss can pass the panel's width.
			eventSection.body().add(small("<html><div style='width:" + EVENT_TEXT_WIDTH + "px'>"
				+ escape(line) + "</div></html>"));
		}

		eventSection.setVisible(true);
		revalidateAll();
	}

	/** Who won the last SOTW/BOTW, shown under the event. An older server (null) adds no lines. */
	public void showEventWinners(@Nullable List<EventWinner> winners)
	{
		onEdt(() ->
		{
			eventWinners = winners == null ? java.util.Collections.emptyList() : winners;
			renderEvents();
		});
	}

	/** One line per event type, for its latest winner: newest first. */
	static List<String> lastWinnerLines(List<EventWinner> winners)
	{
		List<String> lines = new java.util.ArrayList<>();
		java.util.Set<String> seen = new java.util.HashSet<>();
		for (EventWinner winner : winners)
		{
			if (seen.add(winner.getType()))
			{
				lines.add(winnerEvent(winner) + ": " + winner.getPlayerName()
					+ ", " + winnerScore(winner.getType(), winner.getGained()));
			}
		}
		return lines;
	}

	/**
	 * The clan's biggest drops in the last 24 hours. Clicking a drop shows its
	 * items; an empty list or an older server (null) hides the section.
	 */
	public void showTopLoots(@Nullable List<TopLoot> loots)
	{
		onEdt(() ->
		{
			topLoots = loots == null ? java.util.Collections.emptyList() : loots;
			renderTopLoots();
		});
	}

	private void renderTopLoots()
	{
		topLootSection.clear("Top loots today");
		if (topLoots.isEmpty())
		{
			topLootSection.setVisible(false);
			revalidateAll();
			return;
		}

		topLootSection.setAside("last 24h");

		int position = 1;
		for (TopLoot loot : topLoots.subList(0, Math.min(TOP_LOOT_ROWS, topLoots.size())))
		{
			boolean open = Objects.equals(loot.getId(), openLootId);
			topLootSection.body().add(lootRow(position++, loot, open));
			if (open)
			{
				topLootSection.body().add(lootItems(loot));
			}
		}

		topLootSection.setVisible(true);
		revalidateAll();
	}

	private JPanel lootRow(int position, TopLoot loot, boolean open)
	{
		JPanel row = new JPanel(new BorderLayout(4, 0));
		row.setAlignmentX(Component.LEFT_ALIGNMENT);
		row.setBackground(open ? ColorScheme.DARK_GRAY_COLOR : ColorScheme.DARKER_GRAY_COLOR);
		row.setBorder(new EmptyBorder(2, 2, 2, 2));
		row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		row.setToolTipText(open ? "Hide items" : "Show items");

		JLabel number = small(position + ".");
		number.setVerticalAlignment(JLabel.TOP);
		row.add(number, BorderLayout.WEST);

		JPanel who = inline();
		JLabel name = new JLabel(loot.getPlayerName());
		name.setForeground(Color.WHITE);
		who.add(name);
		who.add(small(loot.getSource()));
		row.add(who, BorderLayout.CENTER);

		JLabel value = new JLabel(shortGp(loot.getTotalValue()));
		value.setForeground(ACCENT);
		value.setVerticalAlignment(JLabel.TOP);
		row.add(value, BorderLayout.EAST);

		row.setMaximumSize(new Dimension(PluginPanel.PANEL_WIDTH, row.getPreferredSize().height));
		row.addMouseListener(new MouseAdapter()
		{
			@Override
			public void mouseClicked(MouseEvent e)
			{
				openLootId = open ? null : loot.getId();
				renderTopLoots();
			}

			@Override
			public void mouseEntered(MouseEvent e)
			{
				row.setBackground(ColorScheme.DARK_GRAY_HOVER_COLOR);
			}

			@Override
			public void mouseExited(MouseEvent e)
			{
				row.setBackground(open ? ColorScheme.DARK_GRAY_COLOR : ColorScheme.DARKER_GRAY_COLOR);
			}
		});
		return row;
	}

	/** The drop's items as icons, biggest stack value first, five to a row. */
	private JPanel lootItems(TopLoot loot)
	{
		JPanel grid = new JPanel(new GridLayout(0, ITEM_COLUMNS, 2, 2));
		grid.setBackground(ColorScheme.DARK_GRAY_COLOR);
		grid.setBorder(new EmptyBorder(2, 16, 4, 2));
		grid.setAlignmentX(Component.LEFT_ALIGNMENT);
		for (TopLoot.Item item : loot.getItems())
		{
			JLabel icon = new JLabel();
			icon.setHorizontalAlignment(JLabel.CENTER);
			icon.setToolTipText("<html>" + escape(item.getName()) + " x " + NUMBERS.format(item.getQuantity())
				+ "<br>" + NUMBERS.format(item.getPrice() * item.getQuantity()) + " gp</html>");
			itemManager.getImage(item.getId(), item.getQuantity(), item.getQuantity() > 1).addTo(icon);
			grid.add(icon);
		}
		grid.setMaximumSize(new Dimension(PluginPanel.PANEL_WIDTH, grid.getPreferredSize().height));
		return grid;
	}

	/**
	 * Three significant figures, the way OSRS players write values: 950, 952K,
	 * 1.25M, 42.8M. Rounded down, so a drop is never shown as more than it was
	 * (and 999,999 is 999K, not 1000K).
	 */
	static String shortGp(long gp)
	{
		if (gp < 1_000)
		{
			return Long.toString(gp);
		}

		String[] units = {"K", "M", "B"};
		double value = gp;
		int unit = -1;
		while (value >= 1_000 && unit < units.length - 1)
		{
			value /= 1_000;
			unit++;
		}

		// Round to three significant figures, then trim a trailing ".0".
		int decimals = value >= 100 ? 0 : value >= 10 ? 1 : 2;
		String text = String.format(Locale.ROOT, "%." + decimals + "f", Math.floor(value * Math.pow(10, decimals)) / Math.pow(10, decimals));
		if (text.contains("."))
		{
			text = text.replaceAll("0+$", "").replaceAll("\\.$", "");
		}
		return text + units[unit];
	}

	/**
	 * The notable items most members around this rank have and this member
	 * does not. Hidden for non-members, an empty list, or an older server.
	 */
	public void showUpgradePath(@Nullable UpgradePath path)
	{
		onEdt(() ->
		{
			upgradePath = path;
			renderUpgradePath();
		});
	}

	/**
	 * Takes an item off the list at once; the next one the server sent moves
	 * up. The plugin saves it and reloads, which refills the list.
	 */
	private void hideUnlock(UpgradePath.Item item)
	{
		if (upgradePath == null)
		{
			return;
		}
		hiddenUnlocks.add(item.getName());
		renderUpgradePath();
		onHideUnlock.accept(item.getName());
	}

	private void renderUpgradePath()
	{
		UpgradePath path = upgradePath;
		List<UpgradePath.Item> items = new ArrayList<>();
		if (path != null)
		{
			for (UpgradePath.Item candidate : path.getItems())
			{
				if (!hiddenUnlocks.contains(candidate.getName()))
				{
					items.add(candidate);
				}
			}
		}
		unlocksSection.clear("Next unlocks");
		if (path == null || items.isEmpty())
		{
			unlocksSection.setVisible(false);
			revalidateAll();
			return;
		}

		String ranks = bandRanks(path.getRanks());
		JLabel caption = small("<html><div style='width:" + NEWS_TEXT_WIDTH + "px'>Most common among "
			+ escape(ranks) + " members that you don't have yet</div></html>");
		caption.setBorder(new EmptyBorder(0, 0, 4, 0));
		unlocksSection.body().add(caption);

		for (UpgradePath.Item item : items.subList(0, Math.min(UNLOCK_ROWS, items.size())))
		{
			unlocksSection.body().add(unlockRow(item));
		}
		unlocksSection.setVisible(true);
		revalidateAll();
	}

	/** "Cadet, Lieutenant and Proselyte": the ranks the server compared with. */
	static String bandRanks(UpgradePath.Ranks ranks)
	{
		List<String> names = new ArrayList<>();
		for (String name : new String[]{ranks.getPrevious(), ranks.getCurrent(), ranks.getNext()})
		{
			if (name != null)
			{
				names.add(name);
			}
		}
		if (names.size() <= 1)
		{
			return names.isEmpty() ? "" : names.get(0);
		}
		return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
	}

		private JPanel unlockRow(UpgradePath.Item item)
	{
		JPanel row = new JPanel(new BorderLayout(6, 1));
		row.setOpaque(false);
		row.setAlignmentX(Component.LEFT_ALIGNMENT);
		row.setBorder(new EmptyBorder(2, 0, 2, 0));

		JLabel icon = new JLabel();
		icon.setPreferredSize(new Dimension(UNLOCK_ICON, UNLOCK_ICON));
		// The sprite, kept for when the pointer leaves; null until it loads.
		Icon[] sprite = new Icon[1];
		boolean[] hovered = new boolean[1];
		if (item.getItemId() != null)
		{
			// Item sprites are 36x32; shrunk to sit beside one line of text.
			net.runelite.client.util.AsyncBufferedImage image = itemManager.getImage(item.getItemId());
			image.onLoaded(() -> SwingUtilities.invokeLater(() ->
			{
				sprite[0] = new ImageIcon(
					net.runelite.client.util.ImageUtil.resizeImage(image, UNLOCK_ICON, UNLOCK_ICON, true));
				if (!hovered[0])
				{
					icon.setIcon(sprite[0]);
				}
			}));
		}
		// Hovering the icon offers to take the item off the list, for good.
		icon.setToolTipText("Remove from suggestions");
		icon.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		icon.addMouseListener(new MouseAdapter()
		{
			@Override
			public void mouseEntered(MouseEvent e)
			{
				hovered[0] = true;
				icon.setIcon(REMOVE_ICON);
			}

			@Override
			public void mouseExited(MouseEvent e)
			{
				hovered[0] = false;
				icon.setIcon(sprite[0]);
			}

			// Released, not clicked: Swing drops a click if the pointer moves a
			// pixel between press and release.
			@Override
			public void mouseReleased(MouseEvent e)
			{
				if (SwingUtilities.isLeftMouseButton(e) && icon.contains(e.getPoint()))
				{
					hideUnlock(item);
				}
			}
		});
		row.add(icon, BorderLayout.WEST);

		JPanel middle = inline();
		JPanel line = new JPanel(new BorderLayout(4, 0));
		line.setOpaque(false);
		line.setAlignmentX(Component.LEFT_ALIGNMENT);
		JLabel name = new JLabel(item.getName());
		name.setForeground(Color.WHITE);
		line.add(name, BorderLayout.CENTER);
		JLabel share = new JLabel(Math.round(item.getShare() * 100) + "%");
		share.setForeground(ACCENT);
		line.add(share, BorderLayout.EAST);
		middle.add(line);

		JProgressBar bar = new JProgressBar(0, 100);
		bar.setValue((int) Math.round(item.getShare() * 100));
		bar.setForeground(ACCENT);
		bar.setBackground(ColorScheme.DARK_GRAY_COLOR);
		bar.setBorder(BorderFactory.createEmptyBorder());
		bar.setPreferredSize(new Dimension(0, 3));
		bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 3));
		bar.setAlignmentX(Component.LEFT_ALIGNMENT);
		middle.add(bar);
		row.add(middle, BorderLayout.CENTER);

		row.setToolTipText(item.getOwners() + " of the members compared have it");
		row.setMaximumSize(new Dimension(PluginPanel.PANEL_WIDTH, row.getPreferredSize().height));
		return row;
	}

	/**
	 * The clan's news: who joined, ranked up, logged something notable or
	 * achieved something, newest first. Empty or an older server (null)
	 * hides the section.
	 */
	public void showNews(@Nullable List<ClanNews> news)
	{
		onEdt(() ->
		{
			newsSection.clear("Clan news");
			if (news == null || news.isEmpty())
			{
				newsSection.setVisible(false);
				revalidateAll();
				return;
			}

			Instant now = Instant.now();
			for (ClanNews line : news.subList(0, Math.min(NEWS_ROWS, news.size())))
			{
				newsSection.body().add(newsRow(line, now));
			}
			newsSection.setVisible(true);
			revalidateAll();
		});
	}

	private static JPanel newsRow(ClanNews line, Instant now)
	{
		JPanel row = new JPanel(new BorderLayout(5, 0));
		row.setOpaque(false);
		row.setAlignmentX(Component.LEFT_ALIGNMENT);
		row.setBorder(new EmptyBorder(1, 0, 1, 0));

		JLabel dot = new JLabel(new Dot(newsColour(line.getKind())));
		dot.setVerticalAlignment(JLabel.TOP);
		dot.setBorder(new EmptyBorder(4, 0, 0, 0));
		row.add(dot, BorderLayout.WEST);

		JLabel time = small(ago(line.getAt(), now));
		time.setVerticalAlignment(JLabel.TOP);
		time.setForeground(ColorScheme.MEDIUM_GRAY_COLOR);

		// An HTML label measures its height as one unwrapped line unless it is
		// told its width, and a two-line item then overflows the row below.
		// The text gets what is left of the panel after the dot and the time.
		int width = NEWS_TEXT_WIDTH - time.getPreferredSize().width;
		JLabel text = new JLabel("<html><div style='width:" + width + "px'><font color='#ffffff'>"
			+ escape(line.getPlayerName()) + "</font> " + escape(line.getText()) + "</div></html>");
		text.setFont(FontManager.getRunescapeSmallFont());
		text.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		row.add(text, BorderLayout.CENTER);
		row.add(time, BorderLayout.EAST);

		row.setMaximumSize(new Dimension(PluginPanel.PANEL_WIDTH, row.getPreferredSize().height));
		return row;
	}

	/** Logo blue for joins, gold rank ups, green log items, purple accomplishments. */
	static Color newsColour(@Nullable String kind)
	{
		if ("joined".equals(kind))
		{
			return new Color(0x2F8FE0);
		}
		if ("rank_up".equals(kind))
		{
			return new Color(0xF2C94C);
		}
		if ("item".equals(kind))
		{
			return ACCENT;
		}
		return new Color(0xC38BFF);
	}

	/** "now", "45m", "3h", "2d", "5w": how long ago, in one short word. */
	static String ago(@Nullable String iso, Instant now)
	{
		if (iso == null)
		{
			return "";
		}
		try
		{
			long minutes = Math.max(0, Duration.between(Instant.parse(iso), now).toMinutes());
			if (minutes < 1)
			{
				return "now";
			}
			if (minutes < 60)
			{
				return minutes + "m";
			}
			if (minutes < 24 * 60)
			{
				return (minutes / 60) + "h";
			}
			long days = minutes / (24 * 60);
			return days < 14 ? days + "d" : (days / 7) + "w";
		}
		catch (DateTimeParseException e)
		{
			return "";
		}
	}

	/** A small filled circle, drawn: the RuneScape font has no bullet glyphs. */
	private static final class Dot implements javax.swing.Icon
	{
		private static final int SIZE = 6;
		private final Color colour;

		private Dot(Color colour)
		{
			this.colour = colour;
		}

		@Override
		public void paintIcon(Component c, java.awt.Graphics g, int x, int y)
		{
			java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
			g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
			g2.setColor(colour);
			g2.fillOval(x, y, SIZE, SIZE);
			g2.dispose();
		}

		@Override
		public int getIconWidth()
		{
			return SIZE;
		}

		@Override
		public int getIconHeight()
		{
			return SIZE;
		}
	}

	/** Adds an event this session recorded to the "Recent activity" list. */
	public void addRecentEvent(OutboxEntry entry)
	{
		onEdt(() ->
		{
			recent.addFirst(entry);
			while (recent.size() > RECENT_LIMIT)
			{
				recent.removeLast();
			}
			renderRecent();
		});
	}

	private void renderRecent()
	{
		activitySection.clear("Recent activity");
		if (recent.isEmpty())
		{
			activitySection.setVisible(false);
			revalidateAll();
			return;
		}

		for (OutboxEntry entry : recent)
		{
			activitySection.body().add(small(describe(entry)));
		}

		activitySection.setVisible(true);
		revalidateAll();
	}

	static String describe(OutboxEntry entry)
	{
		com.google.gson.JsonObject payload = entry.getPayload();
		switch (entry.getType())
		{
			case LedgerEventType.BOSS_KC:
				return payload.get("boss").getAsString() + " kc " + NUMBERS.format(payload.get("kc").getAsInt());
			case LedgerEventType.LOOT:
				return payload.get("source").getAsString() + ": "
					+ NUMBERS.format(payload.get("totalValue").getAsLong()) + " gp";
			case LedgerEventType.COLLECTION_LOG_ITEM:
				return "New log slot: " + payload.get("itemName").getAsString();
			case LedgerEventType.PET:
				return "Pet";
			default:
				return entry.getType();
		}
	}

	public void setPendingCount(int pending)
	{
		onEdt(() ->
		{
			pendingLabel.setText(pending == 1 ? "1 event waiting to send" : pending + " events waiting to send");
			pendingLabel.setVisible(pending > 0);
		});
	}

	private JProgressBar rankProgress(MemberStatus member)
	{
		JProgressBar bar = new JProgressBar();
		bar.setAlignmentX(Component.LEFT_ALIGNMENT);
		bar.setForeground(ACCENT);
		bar.setBackground(ColorScheme.DARK_GRAY_COLOR);
		bar.setStringPainted(true);
		bar.setPreferredSize(new Dimension(0, 16));

		Double nextThreshold = member.getNextRankThreshold();
		if (member.getNextRank() == null || nextThreshold == null)
		{
			bar.setMaximum(1);
			bar.setValue(1);
			bar.setString("Top rank");
			return bar;
		}

		double floor = member.getCurrentRankThreshold();
		int span = (int) Math.max(1, nextThreshold - floor);
		int into = (int) Math.max(0, Math.min(span, member.getPoints() - floor));
		bar.setMaximum(span);
		bar.setValue(into);
		bar.setString(NUMBERS.format(Math.ceil(nextThreshold - member.getPoints())) + " pts to " + member.getNextRank());
		return bar;
	}

	/** A line under the title, shown only when the member has something to act on. */
	private void status(String text)
	{
		statusLabel.setText(text);
		statusLabel.setVisible(!text.isEmpty());
	}

	private void revalidateAll()
	{
		revalidate();
		repaint();
	}

	/** A see-through holder that stacks its children, for parts of a section that change. */
	private static JPanel inline()
	{
		JPanel panel = new JPanel();
		panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
		panel.setOpaque(false);
		panel.setAlignmentX(Component.LEFT_ALIGNMENT);
		return panel;
	}

	private static JLabel small(String text)
	{
		JLabel label = new JLabel(text);
		label.setFont(FontManager.getRunescapeSmallFont());
		label.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		label.setAlignmentX(Component.LEFT_ALIGNMENT);
		return label;
	}

	/** A hairline between two parts of a section. */
	private static JPanel divider()
	{
		JPanel line = new JPanel();
		line.setBackground(ColorScheme.MEDIUM_GRAY_COLOR);
		line.setAlignmentX(Component.LEFT_ALIGNMENT);
		line.setMaximumSize(new Dimension(PluginPanel.PANEL_WIDTH, 1));
		line.setPreferredSize(new Dimension(EVENT_TEXT_WIDTH, 1));

		JPanel spaced = new JPanel(new BorderLayout());
		spaced.setOpaque(false);
		spaced.setAlignmentX(Component.LEFT_ALIGNMENT);
		spaced.setBorder(new EmptyBorder(5, 0, 5, 0));
		spaced.add(line, BorderLayout.CENTER);
		spaced.setMaximumSize(new Dimension(PluginPanel.PANEL_WIDTH, 11));
		return spaced;
	}

	private static JLabel wrapped(String text)
	{
		JLabel label = small("<html>" + escape(text) + "</html>");
		label.setMaximumSize(new Dimension(PluginPanel.PANEL_WIDTH, Integer.MAX_VALUE));
		return label;
	}

	private static JPanel row(String left, String right)
	{
		JPanel row = new JPanel(new GridLayout(1, 2));
		row.setOpaque(false);
		row.setAlignmentX(Component.LEFT_ALIGNMENT);
		JLabel l = new JLabel(left);
		l.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		JLabel r = new JLabel(right, JLabel.RIGHT);
		r.setForeground(Color.WHITE);
		row.add(l);
		row.add(r);
		return row;
	}

	/** One line on what the clan is, for players who are not in it. */
	private static JLabel pitch()
	{
		JLabel label = wrapped("Irons Grotto is an ironman clan: ranks earned from your account, "
			+ "SOTW and BOTW every week, and events checked by this plugin.");
		label.setForeground(Color.WHITE);
		return label;
	}

	/**
	 * The bottom row: Dashboard for members, About the clan for everyone else,
	 * and Discord. Hidden when the server sent no links (an older server).
	 */
	private void fillLinks(@Nullable MeResponse.Links links, boolean member)
	{
		linksRow.removeAll();
		if (links != null && member && links.getDashboard() != null)
		{
			linksRow.add(linkButton("Dashboard", links.getDashboard()));
		}
		if (links != null && !member && links.getAbout() != null)
		{
			linksRow.add(linkButton("About the clan", links.getAbout()));
		}
		if (links != null && links.getDiscord() != null)
		{
			linksRow.add(linkButton("Discord", links.getDiscord()));
		}
		linksRow.setMaximumSize(new Dimension(PluginPanel.PANEL_WIDTH, linksRow.getPreferredSize().height));
		linksRow.setVisible(linksRow.getComponentCount() > 0);
	}

	private static JButton linkButton(String text, String url)
	{
		JButton button = new JButton(text);
		button.setAlignmentX(Component.LEFT_ALIGNMENT);
		button.addActionListener(e -> LinkBrowser.browse(url));
		return button;
	}

	/** SOTW or BOTW, from the event type the server sends. */
	static String shortType(@Nullable String eventType)
	{
		return eventType == null ? "Event" : eventType.toUpperCase(java.util.Locale.ROOT);
	}

	/** A win's score: XP short (3.12M xp), kills in full (236 kc). */
	static String winnerScore(@Nullable String eventType, long gained)
	{
		String amount = "botw".equals(eventType) ? NUMBERS.format(gained) : shortGp(gained);
		return amount + " " + gainUnit(eventType);
	}

	/** The skill or boss a win was on: what members call it, or its full name on an older server. */
	static String winnerEvent(EventWinner winner)
	{
		return winner.getMetricShortName() != null ? winner.getMetricShortName() : winner.getMetricName();
	}

	/** What a competition's "gained" counts: experience for a skill week, kills for a boss week. */
	static String gainUnit(@Nullable String eventType)
	{
		return "botw".equals(eventType) ? "kc" : "xp";
	}

	static String timeLeft(String verb, @Nullable String iso)
	{
		if (iso == null)
		{
			return "";
		}

		try
		{
			Duration left = Duration.between(Instant.now(), Instant.parse(iso));
			if (left.isNegative())
			{
				return verb.equals("Ends") ? "Ended" : "Starting soon";
			}
			long days = left.toDays();
			long hours = left.minusDays(days).toHours();
			long minutes = left.minusDays(days).minusHours(hours).toMinutes();
			String span = days > 0 ? days + "d " + hours + "h" : hours > 0 ? hours + "h " + minutes + "m" : minutes + "m";
			return verb + " in " + span;
		}
		catch (DateTimeParseException e)
		{
			return "";
		}
	}

	private static String escape(String text)
	{
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	/** A red X on a dark red tile, the size of an unlock's sprite. */
	private static Icon removeIcon()
	{
		BufferedImage image = new BufferedImage(UNLOCK_ICON, UNLOCK_ICON, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = image.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setColor(new Color(58, 30, 30));
		g.fillRoundRect(0, 0, UNLOCK_ICON, UNLOCK_ICON, 4, 4);
		g.setColor(REMOVE_RED);
		g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
		int inset = 5;
		g.drawLine(inset, inset, UNLOCK_ICON - inset, UNLOCK_ICON - inset);
		g.drawLine(UNLOCK_ICON - inset, inset, inset, UNLOCK_ICON - inset);
		g.dispose();
		return new ImageIcon(image);
	}

	private static void onEdt(Runnable runnable)
	{
		if (SwingUtilities.isEventDispatchThread())
		{
			runnable.run();
		}
		else
		{
			SwingUtilities.invokeLater(runnable);
		}
	}
}
