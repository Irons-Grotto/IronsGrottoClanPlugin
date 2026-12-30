package com.ironsgrotto.character;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class CharacterSyncTest
{
	@Test
	public void refusesInMinigamesWithTheirOwnGear()
	{
		assertEquals("You can't update your character in Last Man Standing. Try again in your own gear.",
			CharacterSync.minigameRefusal(true, false));
		assertEquals("You can't update your character in the Gauntlet. Try again in your own gear.",
			CharacterSync.minigameRefusal(false, true));
	}

	@Test
	public void sendsAnywhereElse()
	{
		assertNull(CharacterSync.minigameRefusal(false, false));
	}
}
