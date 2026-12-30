package com.ironsgrotto.showcase;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class ShowcaseMenuTest
{
	@Test
	public void addsToTheEndAndRemovesByItem()
	{
		// Ids small enough to be taken for a list index by mistake.
		assertEquals(List.of(3, 1, 2), ShowcaseMenu.toggled(List.of(3, 1), 2));
		assertEquals(List.of(3), ShowcaseMenu.toggled(List.of(3, 1), 1));
	}

	@Test
	public void saysWhatChangedAndHowFullItIs()
	{
		assertEquals("Added Gull to your showcase (2/5).", ShowcaseMenu.savedMessage("Gull", true, 2));
		assertEquals("Removed Gull from your showcase (1/5).", ShowcaseMenu.savedMessage("Gull", false, 1));
		assertEquals("Your showcase is empty, so it shows your rarest items.", ShowcaseMenu.savedMessage("Gull", false, 0));
	}
}
