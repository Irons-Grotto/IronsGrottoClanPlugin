package com.ironsgrotto.api.model;

import java.util.ArrayList;
import java.util.List;
import lombok.Data;

/** {@code GET} and {@code PUT /api/plugin/v1/showcase}: what {@code !showcase} shows for the member. */
@Data
public class Showcase
{
	/** False while it shows their rarest items because they never picked. */
	private boolean isPicked;
	private List<MemberCard.Item> items = new ArrayList<>();
}
