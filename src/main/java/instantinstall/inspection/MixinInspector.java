package instantinstall.inspection;

import java.util.Collection;
import java.util.List;

import modinjector.bytecode.ClassTools;
import modinjector.game.Game;
import modinjector.game.Names;
import modinjector.mixin.ConstructorHooks;
import modinjector.mixin.Injectors;
import modinjector.mixin.MixinConfigs;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.Inject;

import static modinjector.mixin.Injectors.values;

/** Finds mixins that a running game can't take or can't lose. */
public final class MixinInspector {

	/** Beginnings of names of the classes that keep chunks of the open world and save it. */
	private static final List<String> WORLD_CLASSES = List.of(
			"net/minecraft/server/level/Chunk",
			"net/minecraft/server/level/DistanceManager",
			"net/minecraft/server/level/ServerChunkCache",
			"net/minecraft/world/level/chunk/",
			"net/minecraft/world/level/storage/"
	);

	/** The only method of these classes that never runs while the world is open. */
	private static final String DELETE_WORLD = "deleteLevel";

	/** Their objects live in the open world. The next world gets new ones, made by constructors that mixins have changed already. */
	private static final List<Class<?>> WORLD_OBJECTS = List.of(BlockEntity.class, Entity.class, Level.class, MinecraftServer.class);

	/** What the methods that save and load objects of the world get. */
	private static final List<String> SAVED_DATA = List.of(Type.getDescriptor(ValueInput.class), Type.getDescriptor(ValueOutput.class));

	private MixinInspector() {}

	static Support inspect(byte[] bytecode) {
		ClassNode signatures = read(bytecode, ClassReader.SKIP_CODE);
		ClassNode mixin = changes(signatures, "<init>") ? read(bytecode, 0) : signatures; // the code of such hooks matters too
		return targets(mixin).stream().map(target -> inspect(mixin, target)).reduce(Support.ANY_TIME, Support::and);
	}

	/** Whether the game keeps something that only works with the mods: objects of the open world or constants. */
	public static boolean areNeeded(Collection<String> mods) {
		try {
			for (IMixinInfo mixin : MixinConfigs.usedMixins(mods)) if (isNeeded(MixinConfigs.nodeOf(mixin))) return true;
			return false;
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	private static boolean isNeeded(ClassNode mixin) {
		return addsEntityData(mixin) || changesSaves(mixin) || changesConstants(mixin) || targets(mixin).stream().anyMatch(target -> changesWorld(mixin, target));
	}

	private static boolean changesSaves(ClassNode node) {
		return node.methods.stream().filter(method -> (method.access & Opcodes.ACC_ABSTRACT) == 0)
				.anyMatch(method -> SAVED_DATA.stream().anyMatch(method.desc::contains));
	}

	/** Whether the mixin replaces a field in a lambda of a static block: what the lambda makes becomes a part of constants. */
	private static boolean changesConstants(ClassNode mixin) {
		return mixin.methods.stream().filter(method -> Injectors.changes(method, "lambda$static$")).flatMap(Injectors::annotations)
				.filter(annotation -> !annotation.desc.equals(Type.getDescriptor(Inject.class)))
				.flatMap(annotation -> values(annotation, "at").stream()).anyMatch(at -> values((AnnotationNode) at, "value").contains("FIELD"));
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
		if ((type == StateDefinition.class || type == StateHolder.class) && changesCode(mixin)) return Support.RESTART; // all states of blocks exist already
		if (addsEntityData(mixin)) return Support.RESTART; // its number may belong to the data of a subclass already

		Support support = changesConstructor && isWorldObject(type) || isWorldClass(target) ? Support.WORLD_CLOSED : Support.ANY_TIME;
		if (changesInitializer && ClassTools.isInitialized(type)) support = support.and(late(mixin, "<clinit>"));
		if (changesConstructor && isCreatedOnce(type)) support = support.and(late(mixin, "<init>"));
		return support;
	}

	private static boolean changesWorld(ClassNode mixin, String target) {
		Class<?> type = find(target);
		if (type == null) return false;
		boolean needsConstructor = mixin.methods.stream().anyMatch(method -> Injectors.changes(method, "<init>") && !Injectors.preparesObjects(method));
		return needsConstructor && isWorldObject(type) || isWorldClass(target) && changesCode(mixin);
	}

	private static boolean isWorldClass(String name) {
		return WORLD_CLASSES.stream().anyMatch(Names.toMojang(name)::startsWith);
	}

	private static boolean isWorldObject(Class<?> type) {
		return WORLD_OBJECTS.stream().anyMatch(object -> object.isAssignableFrom(type));
	}

	/** Whether the mixin changes code that can run in an open world, and does not only add fields and methods to the class. */
	private static boolean changesCode(ClassNode mixin) {
		return mixin.methods.stream().flatMap(Injectors::annotations).anyMatch(annotation -> annotation.desc.equals(Type.getDescriptor(Overwrite.class))
				|| values(annotation, "method").stream().anyMatch(method -> !Names.toMojang(method.toString().split("\\(")[0]).equals(DELETE_WORLD)));
	}

	/** For hooks of a method that has run already and never will again. */
	private static Support late(ClassNode mixin, String method) {
		return mixin.methods.stream().filter(hook -> Injectors.changes(hook, method)).map(MixinInspector::late).reduce(Support.ANY_TIME, Support::and);
	}

	private static Support late(MethodNode hook) {
		if (ConstructorHooks.canRunLate(hook)) return Support.ANY_TIME;
		return ConstructorHooks.changesValue(hook) ? Support.UNCERTAIN : Support.RESTART;
	}

	/** The game itself and its parts that live as long as it does, like the settings or the renderer. */
	private static boolean isCreatedOnce(Class<?> type) {
		if (type == PackRepository.class) return false; // every world has its own one too
		try {
			return Game.parts().stream().anyMatch(part -> part.getClass() == type);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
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
		return MixinConfigs.mixinTargets(node);
	}
}
