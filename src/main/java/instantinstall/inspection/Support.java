package instantinstall.inspection;

/** What a mod needs to be loaded, from the least to the most demanding. */
public enum Support {

	ANY_TIME,
	/** The mod changes values that the game has calculated. Only loading shows whether they can be replaced. */
	UNCERTAIN,
	WORLD_CLOSED,
	RESTART;

	/** Closing the world is too much for a mod that may not even load. */
	public Support and(Support other) {
		if (this != other && this != ANY_TIME && other != ANY_TIME) return RESTART;
		return compareTo(other) > 0 ? this : other;
	}
}
