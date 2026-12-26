package game.knot;

import java.net.URL;
import java.net.URLClassLoader;

/** The library finds the class loader of Fabric by "knot" in the name of its class. */
public class Loader extends URLClassLoader {

	public Loader(URL classes, ClassLoader parent) {
		super(new URL[]{classes}, parent);
	}
}
