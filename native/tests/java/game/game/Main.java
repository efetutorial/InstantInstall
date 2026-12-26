package game;

import game.knot.Loader;
import java.nio.file.Path;

/** Stands for the game with the mod: loads the library and then runs modinjector.Tests. */
public class Main {

	/** @param args - the library and the folder with classes of the core */
	public static void main(String[] args) throws Exception {
		Loader loader = new Loader(Path.of(args[1]).toUri().toURL(), Main.class.getClassLoader());
		Thread.currentThread().setContextClassLoader(loader);
		System.load(args[0]);
		loader.loadClass("modinjector.Tests").getMethod("run").invoke(null);
		System.exit(0); // some tests leave threads
	}
}
