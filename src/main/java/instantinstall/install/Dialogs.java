package instantinstall.install;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import instantinstall.inspection.Compatibility.Conflict;
import instantinstall.install.Installer.State;
import instantinstall.modrinth.Project;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** What the player is asked and told. The texts are in the translations, by the name of the question. */
final class Dialogs {

	private static final Minecraft minecraft = Minecraft.getInstance();

	private Dialogs() {}

	static void askAboutDropped(Collection<Project> mods, Runnable agreed) {
		String names = mods.stream().map(mod -> mod.title() + " " + mod.version()).collect(Collectors.joining(", "));
		ask("dropped", mods.iterator().next().title(), Component.literal(names), agreed, () -> {});
	}

	/** @param refused - called before agreed too */
	static void ask(String question, String subject, Component details, Runnable agreed, Runnable refused) {
		String key = "instant-install." + question;
		Screen previous = minecraft.gui.screen();
		minecraft.gui.setScreen(new ConfirmScreen(isAgreed -> {
			minecraft.gui.setScreen(previous);
			if (isAgreed) agreed.run();
		}, Component.translatable(key + ".title", subject), Component.translatable(key + ".message", details),
				Component.translatable(key + ".yes"), CommonComponents.GUI_CANCEL) {
			@Override
			public void removed() { // the game can show something else too, such as the screen of death
				refused.run();
			}
		});
	}

	static void show(String problem, Project project, List<Conflict> conflicts) {
		show(Component.translatable("instant-install." + problem + ".title", project.title()), describe(conflicts));
	}

	static void showUpdates(Map<State, List<Project>> results) {
		MutableComponent message = Component.empty();
		results.forEach((state, projects) -> message.append(Component.translatable("instant-install.updates." + state.name().toLowerCase(Locale.ROOT),
				projects.stream().map(Project::title).collect(Collectors.joining(", ")))).append("\n"));
		show(Component.translatable("instant-install.updates.title"), message);
	}

	static void showRefused(List<String> files) {
		show(Component.translatable("instant-install.refused.title"), Component.translatable("instant-install.refused.message", String.join(", ", files)));
	}

	static void show(Component title, Component message) {
		Screen previous = minecraft.gui.screen();
		minecraft.gui.setScreen(new AlertScreen(() -> minecraft.gui.setScreen(previous), title, message));
	}

	private static Component describe(List<Conflict> conflicts) {
		MutableComponent result = Component.empty();
		for (Conflict conflict : conflicts) {
			ModDependency dependency = conflict.dependency();
			String versions = dependency.getVersionRequirements().stream().map(VersionPredicate::toString).collect(Collectors.joining(" / "));
			String key = conflict.isMissing() ? "instant-install.conflict.missing" : "instant-install.conflict.breaks";
			result.append(Component.translatable(key, conflict.mod().getName(), dependency.getModId(), versions)).append("\n");
		}
		return result;
	}

	static String names(Stream<? extends ModMetadata> mods) {
		return mods.map(ModMetadata::getName).distinct().collect(Collectors.joining(", "));
	}
}
