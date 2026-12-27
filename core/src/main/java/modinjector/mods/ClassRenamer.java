package modinjector.mods;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import net.fabricmc.loader.impl.metadata.ParseMetadataException;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Moves all classes of a jar to another package: the JVM can't unload the old version of a mod, so their names are taken.
 * Names of classes and packages change everywhere: in code, in strings for reflection, in mixin configs, entrypoints and services.
 */
public final class ClassRenamer extends Remapper {

	/** At least two words with dots or slashes between them, like a class or a package. */
	private static final Pattern NAME = Pattern.compile("[\\w$-]+((\\.[\\w$-]+)+|(/[\\w$-]+)+)");
	private static final Pattern REFMAP = Pattern.compile("(\"refmap\"\\s*:\\s*\")");
	private static final String SERVICES = "META-INF/services/";

	private static final String FOLDER = "modinjector_update";
	private static int updates;

	private final String folder;
	/** Nested mods that are not loaded from this jar. */
	private final Predicate<String> isSkipped;
	/** Classes and packages of the jar. */
	private final Set<String> names = new HashSet<>();
	/** Fields that mixins add. With the old names they would get the values that the old version has left in objects. */
	private final Set<String> fields = new HashSet<>();

	private ClassRenamer(String folder, Predicate<String> isSkipped) {
		super(Opcodes.ASM9);
		this.folder = folder;
		this.isSkipped = isSkipped;
	}

	/** A package for classes of one more update. */
	public static String nextFolder() {
		return FOLDER + ++updates;
	}

	/** The package that the class was moved to, an empty string if it was not. */
	static String folderOf(String className) {
		return className.startsWith(FOLDER) ? className.substring(0, className.indexOf('/')) : "";
	}

	/** @param isSkipped - tells by the id which nested mods stay as they are */
	public static byte[] rename(byte[] jar, String folder, Predicate<String> isSkipped) throws IOException, ParseMetadataException {
		ClassRenamer renamer = new ClassRenamer(folder, isSkipped);
		renamer.collect(ModReader.readJar(jar));
		return renamer.rename(ModReader.readJar(jar));
	}

	private void collect(Map<String, byte[]> files) throws IOException, ParseMetadataException {
		for (Map.Entry<String, byte[]> file : files.entrySet()) {
			if (isClass(file.getKey())) collect(file.getValue());
			else if (isRenamedJar(file)) collect(ModReader.readJar(file.getValue()));
		}
	}

	private void collect(byte[] bytecode) {
		ClassNode node = new ClassNode();
		new ClassReader(bytecode).accept(node, ClassReader.SKIP_CODE);
		boolean isNative = node.methods.stream().anyMatch(method -> (method.access & Opcodes.ACC_NATIVE) != 0);
		if (isNative || node.name.startsWith("net/minecraft/") || node.name.startsWith("com/mojang/")) {
			throw new UnsupportedOperationException(node.name + " can't be renamed, native code or its package depends on the name");
		}
		names.add(node.name);
		for (int end = node.name.lastIndexOf('/'); end > 0; end = node.name.lastIndexOf('/', end - 1)) names.add(node.name.substring(0, end));
		if (!ModReader.isMixin(bytecode)) return;
		for (FieldNode field : node.fields) if ((field.access & Opcodes.ACC_PRIVATE) != 0 && !isShadow(field)) fields.add(node.name + "." + field.name);
	}

	private static boolean isShadow(FieldNode field) {
		return field.visibleAnnotations != null && field.visibleAnnotations.stream().anyMatch(annotation -> annotation.desc.equals(Type.getDescriptor(Shadow.class)));
	}

	private byte[] rename(Map<String, byte[]> files) throws IOException, ParseMetadataException {
		ByteArrayOutputStream result = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(result)) {
			zip.setLevel(Deflater.NO_COMPRESSION);
			for (Map.Entry<String, byte[]> file : files.entrySet()) {
				String name = file.getKey();
				byte[] content = file.getValue();
				if (isClass(name)) {
					write(zip, folder + "/" + name, renameClass(content));
				} else if (isRenamedJar(file)) {
					write(zip, name, rename(ModReader.readJar(content)));
				} else if (name.startsWith(SERVICES)) {
					write(zip, SERVICES + renameIn(name.substring(SERVICES.length())), renameText(content));
				} else if (name.startsWith("assets/") || name.startsWith("data/") || name.startsWith("META-INF/")) {
					write(zip, name, content);
				} else {
					if (name.endsWith(".json")) content = renameText(content);
					write(zip, name, content);
					write(zip, folder + "/" + name, content); // classes look for files next to them, and Mixin must not find the old refmap
				}
			}
		}
		return result.toByteArray();
	}

	private static void write(ZipOutputStream zip, String name, byte[] content) throws IOException {
		zip.putNextEntry(new ZipEntry(name));
		zip.write(content);
	}

	private static boolean isClass(String file) {
		return file.endsWith(".class") && !file.startsWith("META-INF/") && !file.endsWith("module-info.class");
	}

	private boolean isRenamedJar(Map.Entry<String, byte[]> file) throws IOException, ParseMetadataException {
		if (!file.getKey().endsWith(".jar")) return false;
		byte[] metadata = ModReader.readJar(file.getValue()).get("fabric.mod.json");
		return metadata != null && !isSkipped.test(ModReader.readMetadata(metadata, file.getKey()).getId());
	}

	private byte[] renameClass(byte[] bytecode) {
		ClassWriter writer = new ClassWriter(0);
		new ClassReader(bytecode).accept(new ClassRemapper(writer, this), 0);
		return writer.toByteArray();
	}

	private byte[] renameText(byte[] content) {
		String text = renameIn(new String(content, StandardCharsets.UTF_8));
		return REFMAP.matcher(text).replaceAll("$1" + folder + "/").getBytes(StandardCharsets.UTF_8);
	}

	private String renameIn(String text) {
		return NAME.matcher(text).replaceAll(name -> Matcher.quoteReplacement(renameName(name.group())));
	}

	private String renameName(String name) {
		String internal = name.replace('.', '/');
		if (names.contains(internal)) return folder + (name.contains("/") ? "/" : ".") + name;
		boolean isDescriptor = name.startsWith("L") && names.contains(internal.substring(1)); // Kotlin writes types this way in its metadata
		return isDescriptor ? "L" + renameName(name.substring(1)) : name;
	}

	@Override
	public String map(String internalName) {
		return names.contains(internalName) ? folder + "/" + internalName : internalName;
	}

	@Override
	public String mapFieldName(String owner, String name, String descriptor) {
		return fields.contains(owner + "." + name) ? name + "$" + folder : name;
	}

	@Override
	public Object mapValue(Object value) {
		return value instanceof String text ? renameIn(text) : super.mapValue(value);
	}
}
