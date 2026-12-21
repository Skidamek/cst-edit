package pl.skidam.iniedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.ErrorKind;
import pl.skidam.cstedit.ParseResult;
import pl.skidam.cstedit.Value;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class IniDocumentTest {
	private static final String OPTIONS = """
			version:3955
			autoJump:false
			soundDevice:""
			resourcePacks:["vanilla","file/Base=Pack.zip"]
			key_key.attack:key.mouse.left
			""";

	private static IniDocument doc(String text) {
		ParseResult<IniDocument> result = IniEdit.parse(text);
		assertTrue(result.isOk(), () -> result.error().toString());
		assertEquals(text, result.document().text());
		return result.document();
	}

	@Test
	void editsMinecraftOptions() {
		IniDocument doc = doc(OPTIONS);
		assertEquals(':', doc.separator());
		assertEquals("[\"vanilla\",\"file/Base=Pack.zip\"]", doc.source(DocPath.of("resourcePacks")));

		doc.set(DocPath.of("autoJump"), Value.bool(true));
		doc.ensure(DocPath.of("fov"), Value.floating(0.5));
		doc.remove(DocPath.of("version"));
		assertEquals("""
				autoJump:true
				soundDevice:""
				resourcePacks:["vanilla","file/Base=Pack.zip"]
				key_key.attack:key.mouse.left
				fov:0.5
				""", doc.text());
	}

	@Test
	void readsServerPropertiesWithColonsAndEmptyValues() {
		IniDocument doc = doc("#Minecraft server properties\nmotd=Join: now\nserver-ip=\nserver-port=25565\n");
		assertEquals('=', doc.separator());
		assertEquals(Value.obj().put("motd", Value.str("Join: now")).put("server-ip", Value.str("")).put("server-port", Value.str("25565")), doc.tree());
		doc.set(DocPath.of("server-ip"), Value.str("0.0.0.0"));
		assertTrue(doc.text().contains("server-ip=0.0.0.0\n"));
	}

	@Test
	void typedPrefixKeysPickTheSeparatorThatKeepsKeysUnique() {
		IniDocument doc = doc("##[general]\n\nB:enabled = 'true';\nB:debug = 'false';\n");
		assertEquals('=', doc.separator());
		assertEquals(List.of("B:enabled", "B:debug"), List.copyOf(doc.tree().members().keySet()));
	}

	@Test
	void sameKeyInTwoSectionsStaysApart() {
		IniDocument doc = doc("[audio]\r\nenabled = true\r\n\r\n; chat\r\n[chat]\r\nenabled = true\n");
		doc.set(DocPath.of("chat", "enabled"), Value.bool(false));
		doc.ensure(DocPath.of("audio", "volume"), Value.integer(80), "percent");
		doc.ensure(DocPath.of("locale"), Value.str("en"));
		assertEquals("locale = en\r\n[audio]\r\nenabled = true\r\n; percent\r\nvolume = 80\r\n\r\n; chat\r\n[chat]\r\nenabled = false\n",
				doc.text());
		doc.remove(DocPath.of("chat"));
		assertEquals("locale = en\r\n[audio]\r\nenabled = true\r\n; percent\r\nvolume = 80\r\n", doc.text());
	}

	@Test
	void addsSectionsAndKeepsAMissingFinalNewline() {
		IniDocument doc = doc("a = 1");
		doc.set(DocPath.of("video", "vsync"), Value.bool(true));
		assertEquals("a = 1\n\n[video]\nvsync = true", doc.text());
		doc.rename(DocPath.of("a"), DocPath.of("video", "b"));
		assertEquals("\n[video]\nvsync = true\nb = 1", doc.text());
	}

	@Test
	void removingWhatWasAddedRestoresTheText() {
		String commentsOnly = "# This is the configuration file for Sodium.\n# See the wiki\n";
		for (String src : List.of("a=1\n", "a=1", "a=1\n\n", "[x]\na=1\n", "[x]\r\na=1\r\n\r\n", commentsOnly, commentsOnly + "\n", "\n[x]\na=1\n", "")) {
			for (DocPath added : List.of(DocPath.of("video", "vsync"), DocPath.of("vsync"))) {
				IniDocument doc = doc(src);
				doc.ensure(added, Value.bool(true));
				doc.remove(DocPath.of(((DocPath.Segment.Key) added.segments().get(0)).name()));
				assertEquals(src, doc.text());
			}
		}
	}

	@Test
	void commentsAttachToTheLineBelow() {
		IniDocument doc = doc("! banner\n\n! one\n! two\nkey=1\n");
		assertEquals(Optional.of("one\ntwo"), doc.comment(DocPath.of("key")));
		doc.setComment(DocPath.of("key"), "new");
		assertEquals("! banner\n\n! new\nkey=1\n", doc.text());
		doc.setComment(DocPath.of("key"), null);
		assertEquals("! banner\n\nkey=1\n", doc.text());
	}

	@Test
	void refusesTextThatWouldNotReadBack() {
		IniDocument doc = doc("a=1\nb=2\n");
		List<Runnable> edits = List.of(
				() -> doc.set(DocPath.of("a"), Value.str("1\nc=3")),
				() -> doc.set(DocPath.of("a"), Value.str(" padded")),
				() -> doc.ensure(DocPath.of("#c"), Value.str("x")),
				() -> doc.ensure(DocPath.of("c=d"), Value.str("x")),
				() -> doc.set(DocPath.of("a"), Value.arr(Value.str("x"))),
				() -> doc.append(DocPath.of("list"), Value.str("x")),
				() -> doc.set(DocPath.of("a", "b"), Value.str("x")),
				() -> doc.set(DocPath.of("s", "t", "u"), Value.str("x")),
				() -> doc.ensure(DocPath.of("s"), Value.obj().put("t", Value.obj())));
		edits.forEach(edit -> assertThrows(EditException.class, edit::run));
		assertEquals("a=1\nb=2\n", doc.text());
	}

	@Test
	void refusesOtherFormats() {
		assertRefused("{\n  \"a\": 1\n}\n", ErrorKind.UNEXPECTED_TOKEN); // JSON
		assertRefused("{\"a\": 1}\n", ErrorKind.UNEXPECTED_TOKEN);
		assertRefused("[\"a\", \"b\"]\n", ErrorKind.UNEXPECTED_TOKEN); // JSON list
		assertRefused("general {\n    B:enabled=true\n}\n", ErrorKind.UNEXPECTED_TOKEN); // Forge 1.12
		assertRefused("server:\n  port: 25565\n", ErrorKind.UNSUPPORTED_SYNTAX); // YAML map
		assertRefused("worlds:\n- a\n- b\n", ErrorKind.UNEXPECTED_TOKEN); // YAML list
		assertRefused("a=1\na=2\n", ErrorKind.DUPLICATE_KEY);
		assertRefused("just prose\n", ErrorKind.UNEXPECTED_TOKEN);
	}

	private static void assertRefused(String text, ErrorKind kind) {
		ParseResult<IniDocument> result = IniEdit.parse(text);
		assertFalse(result.isOk(), text);
		assertEquals(kind, result.error().kind(), text);
	}

	@Test
	void reportsExactErrorPositions() {
		var error = IniEdit.parse("é=1\n  é bad\n").error();
		assertEquals(List.of(2, 3, 7), List.of(error.line(), error.column(), error.byteOffset()));
		byte[] latin1 = "a=1\r\nb=\u00e9\n".getBytes(StandardCharsets.ISO_8859_1);
		var invalid = IniEdit.parse(latin1).error();
		assertEquals(ErrorKind.INVALID_UTF8, invalid.kind());
		assertEquals(List.of(2, 3, 7), List.of(invalid.line(), invalid.column(), invalid.byteOffset()));
	}

	@Test
	void randomEditsMatchAModelAndTouchOnlyTheirLines() {
		IniFuzzMain.run(0x5EED, 20_000);
	}

	@Test
	void setOnASectionKeepsCommentsOfWhatStays() {
		IniDocument doc = doc("[audio]\n; loudness\nvolume = 80\nmuted = false\n\n[chat]\non = 1\n");
		doc.set(DocPath.of("audio"), Value.obj().put("volume", Value.integer(50)).put("device", Value.str("hdmi")));
		assertEquals("[audio]\n; loudness\nvolume = 50\ndevice = hdmi\n\n[chat]\non = 1\n", doc.text());
	}

	@Test
	void writesNewFiles() {
		Value.Obj tree = Value.obj()
				.put("video", Value.obj().put("vsync", Value.bool(true)))
				.put("motd", Value.str("hi"));
		Comments comments = Comments.builder().banner("My mod\nSettings").put(DocPath.of("video"), "screen").put(DocPath.of("motd"), "greeting").build();
		String text = new String(IniEdit.write(tree, comments), StandardCharsets.UTF_8);
		assertEquals("# My mod\n# Settings\n\n# greeting\nmotd=hi\n\n# screen\n[video]\nvsync=true\n", text);
		assertEquals("a:1\n", new String(IniEdit.write(Value.obj().put("a", Value.integer(1)), Comments.NONE, ':'), StandardCharsets.UTF_8));
	}
}
