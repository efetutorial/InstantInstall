package instantinstall.inspection;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import modinjector.bytecode.ClassTools;
import modinjector.game.Names;
import modinjector.mixin.ConstructorHooks;
import modinjector.mixin.Injectors;
import net.minecraft.client.Minecraft;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.gen.Invoker;

import static modinjector.mixin.Injectors.values;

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

	/** What the methods that save and load objects of the world get. */
	private static final List<String> SAVED_DATA = List.of(Type.getDescriptor(ValueInput.class), Type.getDescriptor(ValueOutput.class));

	private MixinInspector() {}

	static Support inspect(byte[] bytecode) {
		ClassNode signatures = read(bytecode, ClassReader.SKIP_CODE);
		ClassNode mixin = changes(signatures, "<init>") ? read(bytecode, 0) : signatures; // the code of such hooks matters too
		return targets(mixin).stream().map(target -> inspect(mixin, target)).max(Comparator.naturalOrder()).orElse(Support.ANY_TIME);
	}

	/** Whether the class is a mixin with hooks in the methods that save or load entities and blocks. */
	static boolean changesSaves(byte[] bytecode) {
		ClassNode node = read(bytecode, ClassReader.SKIP_CODE);
		return !targets(node).isEmpty() && node.methods.stream().filter(method -> (method.access & Opcodes.ACC_ABSTRACT) == 0)
				.anyMatch(method -> SAVED_DATA.stream().anyMatch(method.desc::contains));
	}

	private static ClassNode read(byte[] bytecode, int flags) {
		ClassNode node = new ClassNode();
		new ClassReader(bytecode).accept(node, flags | ClassReader.SKIP_DEBUG);
		return node;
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
		return mixin.methods.stream().filter(method -> Injectors.changes(method, "<init>")).allMatch(ConstructorHooks::canRunLate);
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
		return mixin.methods.stream().anyMatch(injector -> Injectors.changes(injector, method));
	}

	/** Whether the mixin calls the constructor by itself, usually to make one more constant of an enum. */
	private static boolean createsObjects(ClassNode mixin) {
		return mixin.methods.stream().flatMap(Injectors::annotations).filter(annotation -> annotation.desc.equals(Type.getDescriptor(Invoker.class)))
				.flatMap(annotation -> values(annotation, "value").stream()).anyMatch("<init>"::equals);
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
}
