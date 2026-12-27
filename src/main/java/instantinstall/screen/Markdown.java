package instantinstall.screen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.apache.commons.lang3.StringEscapeUtils;
import org.apache.commons.lang3.StringUtils;

/**
 * Splits a description into blocks. It knows the common part of Markdown and HTML and drops the rest.
 * Descriptions are written by strangers, so no pattern here has a repeated group, Java needs a deep stack for them,
 * and long searches have limits.
 */
final class Markdown {

	sealed interface Block {}

	record Heading(Component text) implements Block {}

	/** @param marker - of a list item, empty for other text */
	record Text(Component text, String marker, int depth) implements Block {}

	record Pictures(List<Image> images) implements Block {}

	/** @param link - what the picture leads to, null if nothing */
	record Image(String url, String title, String link) {}

	private static final int MAX_LENGTH = 50_000; // the longest descriptions of popular mods have 27 thousand characters
	private static final int MAX_PICTURES = 40;
	private static final int MAX_DEPTH = 4; // of lists, text needs some width
	private static final int MAX_STYLES = 8; // inside each other, the game draws them recursively
	private static final int SPACES_PER_LEVEL = 2; // the least indent of a nested list

	private static final Pattern ATTRIBUTE = Pattern.compile("(?i)\\b(href|src|alt)\\s*=\\s*[\"']([^\"']*)[\"']");
	private static final Pattern HTML_IMAGE = Pattern.compile("(?i)<img\\b([^<>]*+)>");
	private static final Pattern HTML_LINK = Pattern.compile("(?is)<a\\b([^<>]*+)>(.{0,2000}?)</a>");
	/** HTML that has the same meaning in Markdown. The last one drops the other tags, but not placeholders such as &lt;player&gt;. */
	private static final Map<Pattern, String> TAGS = new LinkedHashMap<>();

	static {
		tag("(?s)<!--.{0,2000}?-->", "");
		tag("</?br\\s*/?>", "\\\\\n");
		tag("<h[1-6]\\b[^<>]*+>\\s*", "\n\n# ");
		tag("<li\\b[^<>]*+>\\s*", "\n- ");
		tag("</?(h[1-6r]|li|p|div|center|details|summary|ul|ol|table|tr|td|th|blockquote)\\b[^<>]*+>", "\n\n");
		tag("</?(b|strong)\\b[^<>]*+>", "**");
		tag("</?(i|em)\\b[^<>]*+>", "*");
		tag("</?(code|kbd)\\b[^<>]*+>", "`");
		tag("\\*{4}", ""); // the end of one bold part and the start of the next one
		tag("\\[(!\\[[^\\[\\]]*+]\\([^()]*+\\))([^\\[\\]]*[^\\[\\]\\s])\\s*]\\(", "[$2]("); // a small picture in a link with text
		tag("(?m)^[ \\t]*+\\[[^\\[\\]]*+]:\\s*http.*$", ""); // links with names are rare, only their text is left
		tag("\\[([^\\[\\]]++)]\\[[^\\[\\]]*+]", "$1");
		tag("</?(a|span|font|u|s|del|ins|sub|sup|small|big|mark|pre|iframe|img|picture|source|video|tbody|thead|section|style|script)\\b[^<>]*+>", "");
	}

	private static final String TARGET = "\\(\\s*+([^()\\s]*+)[^()]*+\\)"; // an address and maybe a title
	private static final Pattern IMAGE = Pattern.compile("(?:\\[\\s*+)?!\\[([^\\[\\]]*+)]" + TARGET + "(?:\\s*+]" + TARGET + ")?");
	private static final Pattern QUOTE = Pattern.compile("^>[>\\s]*(\\[!\\w+])?\\s*");
	private static final Pattern HEADING = Pattern.compile("#{1,6}\\s++(.*)");
	private static final Pattern RULE = Pattern.compile("[-\\s]{3,}|[*\\s]{3,}|[_\\s]{3,}|=+");
	private static final Pattern ITEM = Pattern.compile("([-*+]|\\d{1,9}[.)])\\s+(.*)");
	private static final Pattern TABLE_RULE = Pattern.compile("[|:\\-\\s]+");
	private static final Pattern INLINE = Pattern.compile("(?<!`)(`++)(?<code>.{1,1000}?)(?<!`)\\1(?!`)"
			+ "|\\[(?<label>\\[?[^\\[\\]]*+]?)]" + TARGET
			+ "|<?(?<address>https?://[^\\s<>()\\[\\]]++)>?"
			+ "|(\\*\\*|(?<!\\w)__)(?<bold>.{1,1000}?)\\6(?!\\*)"
			+ "|(?<!\\w)([*_])(?<italic>\\S.{0,1000}?)\\8(?!\\w)"
			+ "|\\\\(?<escaped>\\p{Punct})", Pattern.DOTALL);

	private final List<Block> blocks = new ArrayList<>();
	private final StringBuilder paragraph = new StringBuilder();
	private String marker = "";
	private int depth;
	private int pictures;
	private boolean isCode;

	private Markdown() {}

	static List<Block> parse(String source) {
		Markdown result = new Markdown();
		String text = withoutFormatting(source.substring(0, Math.min(source.length(), MAX_LENGTH)));
		toMarkdown(text).lines().forEach(result::add);
		result.finish();
		return result.blocks;
	}

	private static String toMarkdown(String html) {
		String text = replace(HTML_IMAGE, html, tag -> "![" + attribute(tag, "alt") + "](" + attribute(tag, "src") + ")");
		text = replace(HTML_LINK, text, tag -> "[" + tag.group(2).strip() + "](" + attribute(tag, "href") + ")");
		for (Map.Entry<Pattern, String> tag : TAGS.entrySet()) text = tag.getKey().matcher(text).replaceAll(tag.getValue());
		return text;
	}

	private static String replace(Pattern pattern, String text, Function<MatchResult, String> replacement) {
		return pattern.matcher(text).replaceAll(match -> Matcher.quoteReplacement(replacement.apply(match)));
	}

	/** @param tag - its first group are the attributes */
	private static String attribute(MatchResult tag, String name) {
		return ATTRIBUTE.matcher(tag.group(1)).results().filter(attribute -> attribute.group(1).equalsIgnoreCase(name))
				.map(attribute -> unescape(attribute.group(2).strip())).findFirst().orElse("");
	}

	private static void tag(String pattern, String replacement) {
		TAGS.put(Pattern.compile("(?i)" + pattern), replacement);
	}

	private void add(String line) {
		String text = line.strip();
		if (text.startsWith("```")) {
			finish();
			isCode = !isCode;
		} else if (isCode) {
			paragraph.append(line).append('\n');
		} else {
			addMarkdown(QUOTE.matcher(text).replaceFirst(""), line.indexOf(text) / SPACES_PER_LEVEL);
		}
	}

	private void addMarkdown(String text, int level) {
		Matcher heading = HEADING.matcher(text);
		Matcher item = ITEM.matcher(text);
		if (text.isEmpty() || RULE.matcher(text).matches()) {
			finish();
		} else if (heading.matches()) {
			finish();
			addWithPictures(StringUtils.stripEnd(heading.group(1), "# "), part -> blocks.add(new Heading(inline(part, MAX_STYLES).withStyle(ChatFormatting.BOLD))));
		} else if (item.matches()) {
			finish();
			marker = Character.isDigit(text.charAt(0)) ? item.group(1) : "•";
			depth = Math.min(level, MAX_DEPTH);
			paragraph.append(item.group(2));
		} else if (text.startsWith("|")) {
			if (!TABLE_RULE.matcher(text).matches()) paragraph.append(StringUtils.strip(text, "|")).append('\n');
		} else {
			boolean isBroken = text.endsWith("\\");
			paragraph.append(text, 0, text.length() - (isBroken ? 1 : 0)).append(isBroken ? '\n' : ' ');
		}
	}

	/** Ends the paragraph. */
	private void finish() {
		String text = paragraph.toString();
		paragraph.setLength(0);
		if (isCode) blocks.add(new Text(Component.literal(text.stripTrailing()).withStyle(ChatFormatting.GRAY), "", 1));
		else addWithPictures(text, part -> blocks.add(new Text(inline(part, MAX_STYLES), marker, depth)));
		marker = "";
		depth = 0;
	}

	private void addWithPictures(String text, Consumer<String> addText) {
		Matcher image = IMAGE.matcher(text);
		int end = 0;
		while (image.find()) {
			addPart(text.substring(end, image.start()), addText);
			end = image.end();
			if (++pictures > MAX_PICTURES) continue;
			if (blocks.isEmpty() || !(blocks.getLast() instanceof Pictures)) blocks.add(new Pictures(new ArrayList<>()));
			((Pictures) blocks.getLast()).images().add(new Image(image.group(2), image.group(1), image.group(3)));
		}
		addPart(text.substring(end), addText);
	}

	private static void addPart(String text, Consumer<String> addText) {
		if (!text.isBlank()) addText.accept(text.strip());
	}

	private static MutableComponent inline(String text, int maxStyles) {
		if (maxStyles == 0) return plain(text);
		MutableComponent result = Component.empty();
		Matcher part = INLINE.matcher(text);
		int end = 0;
		while (part.find()) {
			result.append(plain(text.substring(end, part.start()))).append(styled(part, maxStyles - 1));
			end = part.end();
		}
		return result.append(plain(text.substring(end)));
	}

	private static Component styled(Matcher part, int maxStyles) {
		if (part.group("code") != null) return Component.literal(part.group("code")).withStyle(ChatFormatting.GRAY);
		if (part.group("label") != null) return link(inline(part.group("label"), maxStyles), part.group(4));
		if (part.group("address") != null) return link(Component.literal(part.group("address")), part.group("address"));
		if (part.group("bold") != null) return inline(part.group("bold"), maxStyles).withStyle(ChatFormatting.BOLD);
		if (part.group("italic") != null) return inline(part.group("italic"), maxStyles).withStyle(ChatFormatting.ITALIC);
		return Component.literal(part.group("escaped"));
	}

	private static Component link(MutableComponent text, String address) {
		Links.parse(address).ifPresent(uri -> text.withStyle(style -> style.withUnderlined(true).withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, uri.toString()))));
		return text;
	}

	private static MutableComponent plain(String text) {
		return Component.literal(unescape(text));
	}

	@SuppressWarnings("deprecation") // its successor is not in the game
	private static String unescape(String text) {
		return withoutFormatting(StringEscapeUtils.unescapeHtml4(text));
	}

	private static String withoutFormatting(String text) {
		return text.replace(String.valueOf(ChatFormatting.PREFIX_CODE), "");
	}
}
