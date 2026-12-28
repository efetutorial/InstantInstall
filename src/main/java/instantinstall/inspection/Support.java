package instantinstall.inspection;

/** What a mod needs to be loaded, from the least to the most demanding. */
public enum Support {

	ANY_TIME,
	/** The mod changes values that the game has calculated. Only loading shows whether they can be replaced. */
	UNCERTAIN,
	WORLD_CLOSED,
	/** Needs no world open and changes values that the game has calculated. Not worth closing a world for. */
	WORLD_CLOSED_UNCERTAIN,
	RESTART;

	/** Closing the world is too much for a mod that may not even load. */
	public Support and(Support other) {
		if (this == RESTART || other == RESTART) return RESTART;
		boolean needsClosed = this == WORLD_CLOSED || this == WORLD_CLOSED_UNCERTAIN
				|| other == WORLD_CLOSED || other == WORLD_CLOSED_UNCERTAIN;
		boolean uncertain = this == UNCERTAIN || this == WORLD_CLOSED_UNCERTAIN
				|| other == UNCERTAIN || other == WORLD_CLOSED_UNCERTAIN;
		if (needsClosed && uncertain) return WORLD_CLOSED_UNCERTAIN;
		return compareTo(other) > 0 ? this : other;
	}
}
