package com.ironsgrotto.character;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.ironsgrotto.api.ApiException;
import com.ironsgrotto.api.GrottoApiClient;
import com.ironsgrotto.api.TokenStore;
import com.ironsgrotto.character.model.GlbExporter;
import com.ironsgrotto.session.AccountIdentity;
import com.ironsgrotto.session.AccountSession;
import java.io.IOException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Model;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;

/**
 * Sends the member's character as it looks right now, with what they are
 * wearing and any pet that's out, for their profile on the site.
 *
 * The game hands over the model in whatever pose it is in, so this waits until
 * the character is standing still.
 *
 * ⚠️ Only ever from the member's click ({@link CharacterButton}), and only once
 * they have agreed to it ({@link CharacterConsent}).
 */
@Slf4j
@Singleton
public class CharacterSync
{
	/** Ticks to wait for the character to stand still. */
	private static final int MAX_WAIT_TICKS = 10;

	/** Worn slots by the name the server knows them by. */
	static final Map<String, EquipmentInventorySlot> SLOTS = new LinkedHashMap<>();

	static
	{
		SLOTS.put("head", EquipmentInventorySlot.HEAD);
		SLOTS.put("cape", EquipmentInventorySlot.CAPE);
		SLOTS.put("amulet", EquipmentInventorySlot.AMULET);
		SLOTS.put("ammo", EquipmentInventorySlot.AMMO);
		SLOTS.put("weapon", EquipmentInventorySlot.WEAPON);
		SLOTS.put("body", EquipmentInventorySlot.BODY);
		SLOTS.put("shield", EquipmentInventorySlot.SHIELD);
		SLOTS.put("legs", EquipmentInventorySlot.LEGS);
		SLOTS.put("gloves", EquipmentInventorySlot.GLOVES);
		SLOTS.put("boots", EquipmentInventorySlot.BOOTS);
		SLOTS.put("ring", EquipmentInventorySlot.RING);
	}

	private final Client client;
	private final AccountSession session;
	private final TokenStore tokens;
	private final GrottoApiClient api;
	private final ItemManager itemManager;
	private final Gson gson;
	private final ClientThread clientThread;
	private final CharacterConsent consent;

	/** Ticks left to stand still in; 0 when not waiting. Client thread only. */
	private int waitTicks;
	private volatile boolean sending;
	private volatile Consumer<String> onMessage = message -> { };

	@Inject
	CharacterSync(Client client, AccountSession session, TokenStore tokens, GrottoApiClient api, ItemManager itemManager,
		Gson gson, ClientThread clientThread, CharacterConsent consent)
	{
		this.client = client;
		this.session = session;
		this.tokens = tokens;
		this.api = api;
		this.itemManager = itemManager;
		this.gson = gson;
		this.clientThread = clientThread;
		this.consent = consent;
	}

	/** Called with a line for the member's chat about how the upload went. */
	public void setOnMessage(Consumer<String> onMessage)
	{
		this.onMessage = onMessage;
	}

	/** The member pressed the button. Client thread. */
	void request()
	{
		AccountIdentity identity = session.getIdentity();
		if (identity == null)
		{
			return;
		}
		if (!tokens.has(identity))
		{
			onMessage.accept("Link your account in the Irons Grotto side panel first.");
			return;
		}
		if (!consent.isGiven())
		{
			consent.ask(() -> clientThread.invokeLater(this::request));
			return;
		}
		if (waitTicks > 0 || sending)
		{
			onMessage.accept("Your character is already updating.");
			return;
		}

		if (isStandingStill(client.getLocalPlayer()))
		{
			send(identity);
			return;
		}
		waitTicks = MAX_WAIT_TICKS;
		onMessage.accept("Stand still for a moment to update your character.");
	}

	@Subscribe
	public void onGameTick(GameTick tick)
	{
		if (waitTicks == 0)
		{
			return;
		}

		AccountIdentity identity = session.getIdentity();
		if (identity == null)
		{
			waitTicks = 0;
		}
		else if (isStandingStill(client.getLocalPlayer()))
		{
			waitTicks = 0;
			send(identity);
		}
		else if (--waitTicks == 0)
		{
			onMessage.accept("Couldn't update your character. Stand still and try again.");
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		if (event.getGameState() == GameState.LOGIN_SCREEN || event.getGameState() == GameState.HOPPING)
		{
			waitTicks = 0;
		}
	}

	static boolean isStandingStill(Player player)
	{
		return player != null && player.getAnimation() == -1 && player.getPoseAnimation() == player.getIdlePoseAnimation();
	}

	/** What to tell a member who is in a minigame that takes their own gear away, or null. */
	@Nullable
	static String minigameRefusal(boolean inLastManStanding, boolean inGauntlet)
	{
		if (!inLastManStanding && !inGauntlet)
		{
			return null;
		}
		return "You can't update your character in " + (inLastManStanding ? "Last Man Standing" : "the Gauntlet")
			+ ". Try again in your own gear.";
	}

	private void send(AccountIdentity identity)
	{
		// The server refuses the gear these hand out, but can't tell when nothing is worn.
		String refusal = minigameRefusal(client.getVarbitValue(VarbitID.BR_INGAME) != 0,
			client.getVarbitValue(VarbitID.PLAYER_IN_GAUNTLET) != 0);
		if (refusal != null)
		{
			onMessage.accept(refusal);
			return;
		}

		JsonObject body;
		try
		{
			body = read();
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("Could not read the character model", e);
			onMessage.accept("Couldn't read your character. Try again.");
			return;
		}

		sending = true;
		api.putCharacter(identity, body).whenComplete((done, error) ->
		{
			sending = false;
			if (error == null)
			{
				onMessage.accept("Character updated. See it on your clan profile.");
				return;
			}
			log.warn("Could not send the character", error);
			onMessage.accept(failureMessage(error));
		});
	}

	static String failureMessage(Throwable error)
	{
		Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
		if (cause instanceof ApiException)
		{
			int status = ((ApiException) cause).getStatus();
			// 403: not a member. 429: pressed too often. 426: outdated plugin. The server words these.
			if ((status == 403 || status == 429 || status == 426) && cause.getMessage() != null)
			{
				return cause.getMessage();
			}
		}
		return "Couldn't update your character. Try again.";
	}

	private JsonObject read() throws IOException
	{
		Model model = client.getLocalPlayer().getModel();
		if (model == null)
		{
			throw new IOException("No player model yet");
		}

		JsonObject body = new JsonObject();
		body.addProperty("model", encode(model, "player"));

		// A pet that isn't drawn yet has no model; the character goes without it.
		NPC pet = client.getFollower();
		Model petModel = pet == null ? null : pet.getModel();
		if (petModel != null)
		{
			body.addProperty("pet", encode(petModel, "pet"));
		}

		body.add("equipment", readEquipment());
		return body;
	}

	private String encode(Model model, String name) throws IOException
	{
		return Base64.getEncoder().encodeToString(GlbExporter.toBytes(gson, client, model, name));
	}

	private JsonArray readEquipment()
	{
		JsonArray equipment = new JsonArray();
		ItemContainer worn = client.getItemContainer(InventoryID.WORN);
		if (worn == null)
		{
			return equipment;
		}

		for (Map.Entry<String, EquipmentInventorySlot> slot : SLOTS.entrySet())
		{
			Item item = worn.getItem(slot.getValue().getSlotIdx());
			if (item == null || item.getId() <= 0)
			{
				continue;
			}
			JsonObject entry = new JsonObject();
			entry.addProperty("slot", slot.getKey());
			entry.addProperty("id", item.getId());
			entry.addProperty("name", itemManager.getItemComposition(item.getId()).getMembersName());
			equipment.add(entry);
		}
		return equipment;
	}
}
