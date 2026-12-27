package instantinstall.install;

import java.util.concurrent.atomic.LongAdder;

import instantinstall.modrinth.Project;

/** How much of a mod and the libraries it needs is downloaded. */
public record Progress(Project project, long size, LongAdder downloaded) {

	public float part() {
		return Math.min(1, downloaded.floatValue() / size);
	}
}
