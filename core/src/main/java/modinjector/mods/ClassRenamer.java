package modinjector.mods;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import net.fabricmc.loader.impl.FabricLoaderImpl;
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
 * Moves all classes of a mod to another folder: the JVM can't unload the old version of the mod, so their names are taken.
 * Strings and files change too, they name classes for reflection, entrypoints, mixins and services.
 */
public final class ClassRenamer extends Remapper {

	private static final String FOLDER = "modinjector_update";
	private static final String SERVICES = "META-INF/services/";
	/** At least two words with dots or slashes between them, like a class or a package. */
	private static final Pattern NAME = Pattern.compile("[\\w$-]+((\\.[\\w$-]+)+|(/[\\w$-]+)+)");
	private static int updates;

	private final String folder;
	/** Classes and packages of the mod. */
	private final Set<String> names = new HashSet<>();
	/** Fields that mixins add. Under the old names they would have values from the old version. */
	private final Set<String> fields = new HashSet<>();

	private ClassRenamer(String folder) {
		super(Opcodes.ASM9);
		this.folder = folder;
	}

	public static String nextFolder() {
		return FOLDER + ++updates;
	}

	/** The folder that the class was moved to, an empty string if it was not. */
	static String folderOf(String className) {
		return className.startsWith(FOLDER) ? className.substring(0, className.indexOf('/')) : "";
	}

	/** @return the jar with the new names */
	public static byte[] rename(byte[] jar, String folder) throws IOException, ParseMetadataException {
		ClassRenamer renamer = new ClassRenamer(folder);
		renamer.collectAll(jar);
		return renamer.renameAll(jar);
	}

	private void collectAll(byte[] jar) throws IOException, ParseMetadataException {
		for (Map.Entry<String, byte[]> file : ModReader.readJar(jar).entrySet()) {
			if (isClass(file.getKey())) collect(file.getValue());
			else if (isNewMod(file.getKey(), file.getValue())) collectAll(file.getValue());
		}
	}

	private byte[] renameAll(byte[] jar) throws IOException, ParseMetadataException {
		ByteArrayOutputStream result = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(result)) {
			for (Map.Entry<String, byte[]> file : ModReader.readJar(jar).entrySet()) write(zip, file.getKey(), file.getValue());
		}
		return result.toByteArray();
	}

	/** Whether the file is a mod inside of the jar. The ones that are loaded already stay as they are. */
	private static boolean isNewMod(String name, byte[] content) throws IOException, ParseMetadataException {
		if (!name.endsWith(".jar")) return false;
		byte[] metadata = ModReader.readJar(content).get("fabric.mod.json");
		return metadata != null && !FabricLoaderImpl.INSTANCE.isModLoaded(ModReader.readMetadata(metadata, name).getId());
	}

	private static boolean isClass(String file) {
		return file.endsWith(".class") && !file.startsWith("META-INF/") && !file.equals("module-info.class");
	}

	private void collect(byte[] bytecode) {
		ClassNode node = new ClassNode();
		new ClassReader(bytecode).accept(node, ClassReader.SKIP_CODE);
		boolean isNative = node.methods.stream().anyMatch(method -> (method.access & Opcodes.ACC_NATIVE) != 0);
		if (isNative || node.name.startsWith("net/minecraft/")) throw new UnsupportedOperationException(node.name + " has to keep its name");

		for (String name = node.name; name.contains("/"); name = name.substring(0, name.lastIndexOf('/'))) names.add(name);
		if (!ModReader.isMixin(bytecode)) return;
		for (FieldNode field : node.fields) if ((field.access & Opcodes.ACC_PRIVATE) != 0 && !isShadow(field)) fields.add(node.name + "." + field.name);
	}

	private static boolean isShadow(FieldNode field) {
		return field.visibleAnnotations != null
				&& field.visibleAnnotations.stream().anyMatch(annotation -> annotation.desc.equals(Type.getDescriptor(Shadow.class)));
	}

	private void write(ZipOutputStream zip, String name, byte[] content) throws IOException, ParseMetadataException {
		if (isClass(name)) {
			ClassWriter writer = new ClassWriter(0);
			new ClassReader(content).accept(new ClassRemapper(writer, this), 0);
			add(zip, folder + "/" + name, writer.toByteArray());
		} else if (isNewMod(name, content)) {
			add(zip, name, renameAll(content));
		} else if (name.startsWith(SERVICES)) {
			add(zip, SERVICES + rename(name.substring(SERVICES.length())), rename(content));
		} else {
			boolean isAsset = name.startsWith("assets/") || name.startsWith("data/");
			add(zip, name, name.endsWith(".json") && !isAsset ? rename(content) : content);
		}
	}

	private static void add(ZipOutputStream zip, String name, byte[] content) throws IOException {
		zip.putNextEntry(new ZipEntry(name));
		zip.write(content);
	}

	private byte[] rename(byte[] text) {
		return rename(new String(text, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
	}

	private String rename(String text) {
		return NAME.matcher(text).replaceAll(found -> Matcher.quoteReplacement(renameName(found.group())));
	}

	private String renameName(String name) {
		String internal = name.replace('.', '/');
		if (names.contains(internal)) return folder + (name.contains("/") ? "/" : ".") + name;
		boolean isDescriptor = name.startsWith("L") && names.contains(internal.substring(1)); // in the metadata of Kotlin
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
		return value instanceof String text ? rename(text) : super.mapValue(value);
	}
}
