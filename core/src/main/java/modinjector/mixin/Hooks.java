package modinjector.mixin;

/** Which hooks of a mixin work. */
public enum Hooks {
	ALL,
	/** The mod is off but can come back: objects that the game creates meanwhile still get everything that the mod needs in them. */
	IN_CONSTRUCTORS,
	NONE
}
