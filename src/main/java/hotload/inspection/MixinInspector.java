package hotload.inspection;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import modinjector.bytecode.ClassTools;
import modinjector.mixin.ConstructorHooks;
import net.minecraft.client.Minecraft;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import modinjector.game.Names;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Finds mixins that a running game can't take. */
final class MixinInspector {

	/** Beginnings of names of the classes that keep chunks of the open world and save it. */
	private static final List<String> WORLD_CLASSES = List.of(
			"net/minecraft/server/level/Chunk",
			"net/minecraft/server/level/DistanceManager",
			"net/minecraft/server/level/ServerChunkCache",
			"net/minecraft/world/level/chunk/",
			"net/minecraft/world/level/storage/"
	);

	/** Their objects live in the open world. The next world gets new ones, made by constructors that mixins have changed already. */
	private static final List<Class<?>> WORLD_OBJECTS = List.of(BlockEntity.class, Entity.class, Level.class, MinecraftServer.class);

	private MixinInspector() {}

	static Support inspect(byte[] bytecode) {
		ClassNode node = new ClassNode();
		new ClassReader(bytecode).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
		if (changes(node, "<init>")) new ClassReader(bytecode).accept(node = new ClassNode(), ClassReader.SKIP_DEBUG); // the code matters too
		ClassNode mixin = node;
		return targets(mixin).stream().map(target -> inspect(mixin, target)).max(Comparator.naturalOrder()).orElse(Support.ANY_TIME);
	}

	private static Support inspect(ClassNode mixin, String target) {
		Class<?> type = find(target);
		if (type == null) return Support.ANY_TIME; // a class of another mod that is not here

		boolean changesConstructor = changes(mixin, "<init>"), changesInitializer = changes(mixin, "<clinit>");
		if (type.isEnum() && (changesConstructor || changesInitializer || createsObjects(mixin))) return Support.RESTART; // all constants exist already
		if (changesInitializer && ClassTools.isInitialized(type)) return Support.RESTART; // it never runs again
		if (changesConstructor && isCreatedOnce(type) && !(type == Minecraft.class && runsLate(mixin))) return Support.RESTART;
		if (addsEntityData(mixin)) return Support.RESTART; // its number may belong to the data of a subclass already

		boolean changesObjects = changesConstructor && WORLD_OBJECTS.stream().anyMatch(object -> object.isAssignableFrom(type));
		return changesObjects || WORLD_CLASSES.stream().anyMatch(Names.toMojang(target)::startsWith) ? Support.WORLD_CLOSED : Support.ANY_TIME;
	}

	/** Whether the injector can call everything that the mixin adds to the constructor after loading. */
	private static boolean runsLate(ClassNode mixin) {
		return mixin.methods.stream().filter(method -> changes(method, "<init>")).allMatch(ConstructorHooks::canRunLate);
	}

	/** The game itself and its parts that live as long as it does, like the settings or the renderer. */
	private static boolean isCreatedOnce(Class<?> type) {
		if (type == PackRepository.class) return false; // every world has its own one too
		return type == Minecraft.class || Arrays.stream(Minecraft.class.getDeclaredFields())
				.anyMatch(field -> Modifier.isFinal(field.getModifiers()) && field.getType() == type && !type.isInterface());
	}

	private static boolean addsEntityData(ClassNode mixin) {
		String type = Type.getDescriptor(EntityDataAccessor.class);
		return mixin.fields.stream().anyMatch(field -> field.desc.equals(type)
				&& (field.visibleAnnotations == null || field.visibleAnnotations.stream().noneMatch(a -> a.desc.equals(Type.getDescriptor(Shadow.class)))));
	}

	/** Whether an injector of the mixin is inside the method. */
	private static boolean changes(ClassNode mixin, String method) {
		return mixin.methods.stream().anyMatch(injector -> changes(injector, method));
	}

	private static boolean changes(MethodNode injector, String method) {
		return annotations(injector).flatMap(annotation -> values(annotation, "method").stream())
				.anyMatch(target -> target.toString().startsWith(method));
	}

	/** Whether the mixin calls the constructor by itself, usually to make one more constant of an enum. */
	private static boolean createsObjects(ClassNode mixin) {
		return mixin.methods.stream().flatMap(MixinInspector::annotations).filter(annotation -> annotation.desc.equals(Type.getDescriptor(Invoker.class)))
				.flatMap(annotation -> values(annotation, "value").stream()).anyMatch("<init>"::equals);
	}

	private static Stream<AnnotationNode> annotations(MethodNode method) {
		return method.visibleAnnotations == null ? Stream.empty() : method.visibleAnnotations.stream();
	}

	private static Class<?> find(String name) {
		try {
			return Class.forName(name.replace('/', '.'), false, MixinInspector.class.getClassLoader());
		} catch (ClassNotFoundException | LinkageError e) {
			return null;
		}
	}

	private static List<String> targets(ClassNode node) {
		List<String> targets = new ArrayList<>();
		if (node.invisibleAnnotations == null) return targets;
		for (AnnotationNode annotation : node.invisibleAnnotations) {
			if (!annotation.desc.equals(Type.getDescriptor(Mixin.class))) continue;
			for (Object target : values(annotation, "value")) targets.add(((Type) target).getInternalName());
			for (Object target : values(annotation, "targets")) targets.add(target.toString().replace('.', '/'));
		}
		return targets;
	}

	/** ASM keeps names and values of an annotation in one list, one after another. */
	private static List<?> values(AnnotationNode annotation, String name) {
		int index = annotation.values == null ? -1 : annotation.values.indexOf(name);
		if (index < 0) return List.of();
		return annotation.values.get(index + 1) instanceof List<?> list ? list : Stream.of(annotation.values.get(index + 1)).toList();
	}
}
