package com.ironsgrotto.api.model;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import lombok.Data;

/** {@code GET /api/plugin/v1/member-card}: what the chat commands show for a member. */
@Data
public class MemberCard
{
	private String playerName;
	/** Rank id, which names the icon. */
	private String rank;
	/** What members call it. */
	private String rankLabel;
	private long points;
	/** Null at the top of the ladder and for mains. */
	@Nullable
	private Long nextRankThreshold;
	/** Place on the leaderboard, for the top 25 only. */
	@Nullable
	private Integer leaderboardPosition;
	private int wins;
	/** The items they picked, or their rarest if they never have. */
	private List<Item> showcase = new ArrayList<>();
	/** Rarest first. Null from a server that does not send it yet. */
	@Nullable
	private List<Item> rarest;

	@Data
	public static class Item
	{
		private String name;
		private int itemId;
	}
}
