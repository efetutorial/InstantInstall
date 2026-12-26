package hotload.inspection;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import modinjector.game.Names;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.Mixin;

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

	private MixinInspector() {}

	static Support inspect(byte[] bytecode) {
		ClassNode node = new ClassNode();
		new ClassReader(bytecode).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
		List<String> targets = targets(node);
		if (targets.isEmpty()) return Support.ANY_TIME;

		// All constants of an enum exist already, their constructor never runs again
		if (node.methods.stream().anyMatch(MixinInspector::changesConstructor) && targets.stream().anyMatch(MixinInspector::isEnum)) return Support.RESTART;
		boolean changesWorld = targets.stream().anyMatch(target -> WORLD_CLASSES.stream().anyMatch(Names.toMojang(target)::startsWith));
		return changesWorld ? Support.WORLD_CLOSED : Support.ANY_TIME;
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

	private static boolean changesConstructor(MethodNode method) {
		return method.visibleAnnotations != null && method.visibleAnnotations.stream()
				.flatMap(annotation -> values(annotation, "method").stream())
				.anyMatch(target -> target.toString().startsWith("<init>"));
	}

	private static boolean isEnum(String name) {
		try {
			return Class.forName(name.replace('/', '.'), false, MixinInspector.class.getClassLoader()).isEnum();
		} catch (ClassNotFoundException | LinkageError e) {
			return false; // a class of another mod that is not here
		}
	}

	/** ASM keeps names and values of an annotation in one list, one after another. */
	private static List<?> values(AnnotationNode annotation, String name) {
		int index = annotation.values == null ? -1 : annotation.values.indexOf(name);
		if (index < 0) return List.of();
		return annotation.values.get(index + 1) instanceof List<?> list ? list : Stream.of(annotation.values.get(index + 1)).toList();
	}
}
