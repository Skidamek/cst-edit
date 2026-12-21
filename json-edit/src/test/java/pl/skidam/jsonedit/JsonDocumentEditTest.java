package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.DocSchema;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;
import pl.skidam.cstedit.ValueReader;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class JsonDocumentEditTest {

	@Test
	void compactJsonStaysCompactOnEditAndInsert() {
		String compact = "{\"quality\":{\"weather\":\"FANCY\",\"clouds\":true},\"fps\":60}";
		JsonDocument doc = JsonEdit.parse(compact).document();
		assertEquals(JsonDialect.STRICT, doc.dialect());

		// No-op edit returns byte-exact input
		doc.set(DocPath.of("fps"), Value.integer(60));
		assertEquals(compact, doc.text());

		// Real edit touches only the target value
		doc.set(DocPath.of("quality", "clouds"), Value.bool(false));
		assertEquals("{\"quality\":{\"weather\":\"FANCY\",\"clouds\":false},\"fps\":60}", doc.text());

		// Inserting a new key adapts to compact style
		doc.ensure(DocPath.of("vsync"), Value.bool(true), "ignored in strict JSON");
		assertEquals("{\"quality\":{\"weather\":\"FANCY\",\"clouds\":false},\"fps\":60,\"vsync\":true}", doc.text());
	}

	@Test
	void json5ModConfigPreservesCommentsUnquotedKeysSingleQuotesAndTrailingCommas() {
		String modConfig = """
				{
				    // Keep user's custom banner
				    enabled: true, // inline note
				    theme: 'dark',
				    tags: [
				        // core tag
				        'alpha',
				        'beta',
				    ],
				}
				""";
		JsonDocument doc = JsonEdit.parse(modConfig).document();
		assertTrue(doc.dialect().comments());
		assertTrue(doc.dialect().unquotedKeys());
		assertTrue(doc.dialect().singleQuotedStrings());
		assertTrue(doc.dialect().trailingCommas());

		doc.set(DocPath.of("enabled"), Value.bool(false));
		doc.ensure(DocPath.of("newKey"), Value.str("hello"), "added option");
		doc.insert(DocPath.of("tags", 0), Value.str("zero"));

		String out = doc.text();
		assertTrue(out.contains("// Keep user's custom banner"), out);
		assertTrue(out.contains("enabled: false, // inline note"), out);
		assertTrue(out.contains("theme: 'dark',"), out);
		assertTrue(out.contains("// added option\n    newKey: 'hello',"), out);
		assertTrue(out.contains("'zero',\n        // core tag\n        'alpha',"), out);
		// Must reparse cleanly under the detected dialect
		assertTrue(JsonEdit.parse(out, doc.dialect()).isOk(), out);
	}

	@Test
	void removingLastMemberPreservesInlineCommentAndStripsCommaInStrictJson() {
		String jsonc = "{\n  \"a\": 1, // keep me\n  \"b\": 2\n}\n";
		JsonDocument doc = JsonEdit.parse(jsonc, new JsonDialect(true, false, false, false, false, false, false)).document();

		doc.remove(DocPath.of("b"));
		assertEquals("{\n  \"a\": 1 // keep me\n}\n", doc.text());
		assertTrue(JsonEdit.parse(doc.bytes(), doc.dialect()).isOk());
	}

	@Test
	void changedListKeepsCommentsOfKeptItems() {
		String input = """
				{
				  "packs": [
				    // player pack
				    "vanilla",
				    "custom",
				    "old"
				  ]
				}
				""";
		JsonDocument doc = JsonEdit.parse(input).document();
		Value.Obj model = Value.obj().put("packs", Value.arr(Value.str("base"), Value.str("vanilla"), Value.str("custom"), Value.str("server")));
		doc.merge(model);

		String out = doc.text();
		assertTrue(out.contains("// player pack\n    \"vanilla\""), out);
		assertFalse(out.contains("\"old\""), out);
		assertEquals(model, doc.tree());
	}

	@Test
	void renamePreservesValueAndCommentsAndRollsBackAtomicallyOnError() {
		String input = "{\n  // old doc\n  \"oldName\": {\n    \"x\": 1\n  }\n}\n";
		JsonDocument doc = JsonEdit.parse(input).document();
		assertEquals(Optional.of("old doc"), doc.comment(DocPath.of("oldName")));

		doc.rename(DocPath.of("oldName"), DocPath.of("newName"));
		assertTrue(doc.text().contains("// old doc\n  \"newName\": {\n    \"x\": 1\n  }"), doc.text());

		byte[] beforeFailure = doc.bytes();
		assertThrows(EditException.class, () -> doc.atomic(d -> {
			d.set(DocPath.of("newName", "x"), Value.integer(99));
			d.set(DocPath.of("newName", "x"), Value.localDate(LocalDate.of(2026, 1, 1)));
		}));
		assertArrayEquals(beforeFailure, doc.bytes());
	}

	@Test
	void strictDialectRejectsCommentsAndNonFiniteFloatsOnWrite() {
		JsonDocument strict = JsonEdit.parse("{\"a\": 1}").document();
		assertThrows(EditException.class, () -> strict.setComment(DocPath.of("a"), "nope"));
		assertThrows(EditException.class, () -> strict.set(DocPath.of("a"), Value.floating(Double.NaN)));
		assertThrows(EditException.class, () -> strict.set(DocPath.of("a"), Value.floating(Double.POSITIVE_INFINITY)));
		assertEquals("{\"a\": 1}", strict.text());
	}

	@Test
	void sourceTextKeepsItsSpellingWithinTheDialect() {
		JsonDocument doc = JsonEdit.parse("{\"text\": \"\\u0027x\", \"rate\": 0.80, \"list\": [ 1,2 ]}").document();
		String before = doc.text();
		for (String key : doc.tree().members().keySet()) doc.setSource(DocPath.of(key), doc.source(DocPath.of(key)));
		assertEquals(before, doc.text());

		doc.setSource(DocPath.of("rate"), "1.50");
		doc.setSource(DocPath.of("list"), "['a', /* b */ 'c',]"); // JSON5 text is respelled for a strict document
		assertEquals("{\"text\": \"\\u0027x\", \"rate\": 1.50, \"list\": [\"a\", \"c\"]}", doc.text());
		assertThrows(EditException.class, () -> doc.setSource(DocPath.of("rate"), "1, \"b\": 2"));
	}

	@Test
	void replacingEveryItemKeepsTheListLayout() {
		JsonDocument doc = JsonEdit.parse("{\n  \"packs\": [\n    \"a\",\n    \"b\"\n  ]\n}\n").document();
		doc.merge(Value.obj().put("packs", Value.arr(Value.str("c"), Value.str("d"))));
		assertEquals("{\n  \"packs\": [\n    \"c\",\n    \"d\"\n  ]\n}\n", doc.text());
	}

	@Test
	void listsKeepTheirCommaSpacing() {
		assertEquals("[\"a\",\"b\"]", inserted("[\"a\"]"));
		assertEquals("[\"b\"]", inserted("[]"));
		assertEquals("[\"a\",\"c\",\"b\"]", inserted("[\"a\",\"c\"]"));
		assertEquals("[\"a\", \"c\", \"b\"]", inserted("[\"a\", \"c\"]"));
	}

	private static String inserted(String list) {
		JsonDocument doc = JsonEdit.parse(list).document();
		doc.append(DocPath.root(), Value.str("b"));
		return doc.text();
	}

	@Test
	void docSchemaAndValueReaderWorkEndToEndWithJsonDocument() {
		DocSchema schema = DocSchema.builder()
				.banner("Mod config")
				.field(DocPath.of("enabled"), Value.bool(true), "toggle feature")
				.field(DocPath.of("nullable"), Value.nil(), "optional value")
				.field(DocPath.of("nested", "port"), Value.integer(25565))
				.build();

		byte[] written = schema.write(JsonEdit::write);
		JsonDocument doc = JsonEdit.parse(written).document();
		assertTrue(doc.dialect().comments());

		ValueReader reader = doc.reader();
		assertTrue(reader.requireBool("enabled"));
		assertTrue(reader.isNull("nullable"));
		assertEquals(25565, reader.requireTable("nested").requireInt("port"));
		assertTrue(reader.unknownKeys().isEmpty());

		// Plain JSON omits comments
		String strictOut = new String(
				JsonEdit.write(schema.defaultTree(), Comments.NONE, JsonDialect.STRICT), StandardCharsets.UTF_8);
		assertTrue(JsonEdit.parse(strictOut, JsonDialect.STRICT).isOk());
		assertFalse(strictOut.contains("//"));
	}

	@Test
	void setKeepsLayoutCommentsAndQuotes() {
		String src = "{\n  // list\n  a: [\n    { id: 1, on: true }, // first\n    { id: 2, on: true }\n  ],\n  b: \"x\", c: 'y'\n}\n";
		JsonDocument doc = JsonEdit.parse(src).document();
		doc.set(DocPath.of("a"), Value.arr(
				Value.obj().put("id", Value.integer(1)).put("on", Value.bool(false)),
				Value.obj().put("id", Value.integer(2)).put("on", Value.bool(true))));
		doc.set(DocPath.of("b"), Value.str("it's"));
		doc.set(DocPath.of("c"), Value.str("z"));
		assertEquals(src.replace("1, on: true", "1, on: false").replace("\"x\"", "\"it's\"").replace("'y'", "'z'"), doc.text());
	}

	@Test
	void anEmptyListIsFilledLikeANewOne() {
		Value.Arr items = Value.arr(Value.obj().put("id", Value.integer(1)));
		String expected = "{\n  \"a\": [\n    {\n      \"id\": 1\n    }\n  ]\n}\n";
		JsonDocument set = JsonEdit.parse("{\n  \"a\": []\n}\n").document();
		set.set(DocPath.of("a"), items);
		assertEquals(expected, set.text());
		JsonDocument appended = JsonEdit.parse("{\n  \"a\": []\n}\n").document();
		appended.append(DocPath.of("a"), items.get(0));
		assertEquals(expected, appended.text());

		JsonDocument commented = JsonEdit.parse("{\n  \"a\": [\n    // nothing yet\n  ]\n}\n").document();
		commented.set(DocPath.of("a"), Value.arr(Value.integer(1)));
		assertTrue(commented.text().contains("// nothing yet"), commented.text());
	}

	@Test
	void parseAllowsWhatTheFileAlreadyUses() {
		assertFalse(JsonEdit.parse("{} // x", JsonDialect.STRICT).isOk());
		JsonDocument plain = JsonEdit.parse("{\"a\": 1}").document();
		assertThrows(EditException.class, () -> plain.setComment(DocPath.of("a"), "no"));
		JsonDocument commented = JsonEdit.parse("{\"a\": 1}", JsonDialect.JSONC).document();
		commented.setComment(DocPath.of("a"), "yes");
		assertTrue(commented.text().contains("// yes"));
	}
}
