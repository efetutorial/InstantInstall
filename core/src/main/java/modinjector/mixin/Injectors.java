package modinjector.mixin;

import java.util.List;
import java.util.stream.Stream;

import modinjector.game.Names;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.injection.Inject;

/** Reads annotations of methods of mixins, like {@code @Inject}. */
public final class Injectors {

	/** Whether the injector adds something to the method. */
	public static boolean changes(MethodNode injector, String method) {
		return annotations(injector).flatMap(annotation -> values(annotation, "method").stream())
				.anyMatch(target -> Names.toMojang(target.toString().replaceFirst("\\(.*", "")).startsWith(method));
	}

	/** Whether the injector adds something to new objects. Other annotations than @Inject change what the game itself puts there. */
	public static boolean preparesObjects(MethodNode injector) {
		return changes(injector, "<init>") && annotations(injector).anyMatch(annotation -> annotation.desc.equals(Type.getDescriptor(Inject.class)));
	}

	public static Stream<AnnotationNode> annotations(MethodNode method) {
		return method.visibleAnnotations == null ? Stream.empty() : method.visibleAnnotations.stream();
	}

	/** ASM keeps names and values of an annotation in one list, one after another. */
	public static List<?> values(AnnotationNode annotation, String name) {
		int index = annotation.values == null ? -1 : annotation.values.indexOf(name);
		if (index < 0) return List.of();
		return annotation.values.get(index + 1) instanceof List<?> list ? list : List.of(annotation.values.get(index + 1));
	}
}
