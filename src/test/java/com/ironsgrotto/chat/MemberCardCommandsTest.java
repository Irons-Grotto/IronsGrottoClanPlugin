package com.ironsgrotto.chat;

import com.ironsgrotto.api.model.MemberCard;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class MemberCardCommandsTest
{
	private static MemberCard card(long points, Long next)
	{
		MemberCard card = new MemberCard();
		card.setPoints(points);
		card.setNextRankThreshold(next);
		return card;
	}

	@Test
	public void pointsShowAgainstTheNextRank()
	{
		assertEquals("1,800/3,000", MemberCardCommands.pointsText(card(1_800, 3_000L)));
	}

	@Test
	public void pointsAtTheTopHaveNoNextRank()
	{
		assertEquals("25,000", MemberCardCommands.pointsText(card(25_000, null)));
	}

	@Test
	public void positionOnlyShowsWhenTheServerSendsOne()
	{
		MemberCard card = card(16_877, 19_000L);
		assertNull(MemberCardCommands.positionText(card));

		card.setLeaderboardPosition(12);
		assertEquals("#12 in the Grotto", MemberCardCommands.positionText(card));
	}

	private static MemberCard.Item item(int id, String name)
	{
		MemberCard.Item item = new MemberCard.Item();
		item.setItemId(id);
		item.setName(name);
		return item;
	}

	@Test
	public void itemsShowTheirIconAndName()
	{
		String message = MemberCardCommands.itemsMessage("Rarest:",
			List.of(item(10551, "Fighter torso"), item(3057, "Mime mask")), id -> id);

		assertEquals("Rarest: <img=10551> Fighter torso, <img=3057> Mime mask",
			message.replaceAll("<col[^>]*>|</col>", ""));
	}

	@Test
	public void itemsStayAsTypedOnAnOlderServer()
	{
		assertNull(MemberCardCommands.itemsMessage("Rarest:", null, id -> id));
	}
}
