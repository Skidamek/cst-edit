package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.DocSchema;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.ReconcilePolicy;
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
		JsonDocument doc = JsonEdit.parseAuto(compact).document();
		assertEquals(JsonDialect.STRICT, doc.dialect());

		// No-op edit returns byte-exact input
		doc.set(DocPath.of("fps"), Value.integer(60));
		assertEquals(compact, doc.textString());

		// Real edit touches only the target value
		doc.set(DocPath.of("quality", "clouds"), Value.bool(false));
		assertEquals("{\"quality\":{\"weather\":\"FANCY\",\"clouds\":false},\"fps\":60}", doc.textString());

		// Inserting a new key adapts to compact style
		doc.insertMember(DocPath.root(), "vsync", Value.bool(true), "ignored in strict JSON");
		assertEquals("{\"quality\":{\"weather\":\"FANCY\",\"clouds\":false},\"fps\":60,\"vsync\":true}", doc.textString());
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
		JsonDocument doc = JsonEdit.parseAuto(modConfig).document();
		assertTrue(doc.dialect().comments());
		assertTrue(doc.dialect().unquotedKeys());
		assertTrue(doc.dialect().singleQuotedStrings());
		assertTrue(doc.dialect().trailingCommas());

		doc.set(DocPath.of("enabled"), Value.bool(false));
		doc.insertMember(DocPath.root(), "newKey", Value.str("hello"), "added option");
		doc.arrayInsert(DocPath.of("tags"), 0, Value.str("zero"));

		String out = doc.textString();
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

		doc.removeMember(DocPath.of("b"));
		assertEquals("{\n  \"a\": 1 // keep me\n}\n", doc.textString());
		assertTrue(JsonEdit.parse(doc.text(), doc.dialect()).isOk());
	}

	@Test
	void lcsArrayReconcilePreservesKeptElementsAndComments() {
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
		JsonDocument doc = JsonEdit.parseAuto(input).document();
		Value.Obj model = Value.obj().put("packs", Value.arr(Value.str("base"), Value.str("vanilla"), Value.str("custom"), Value.str("server")));
		doc.reconcile(model, ReconcilePolicy.SYNC);

		String out = doc.textString();
		assertTrue(out.contains("// player pack\n    \"vanilla\""), out);
		assertFalse(out.contains("\"old\""), out);
		assertEquals(model, doc.tree());
	}

	@Test
	void renamePreservesValueAndCommentsAndRollsBackAtomicallyOnError() {
		String input = "{\n  // old doc\n  \"oldName\": {\n    \"x\": 1\n  }\n}\n";
		JsonDocument doc = JsonEdit.parseAuto(input).document();
		assertEquals(Optional.of("old doc"), doc.attachedComment(DocPath.of("oldName")));

		doc.rename(DocPath.of("oldName"), DocPath.of("newName"));
		assertTrue(doc.textString().contains("// old doc\n  \"newName\": {\n    \"x\": 1\n  }"), doc.textString());

		byte[] beforeFailure = doc.text();
		assertThrows(EditException.class, () -> doc.atomic(d -> {
			d.set(DocPath.of("newName", "x"), Value.integer(99));
			d.set(DocPath.of("newName", "x"), Value.localDate(LocalDate.of(2026, 1, 1)));
		}));
		assertArrayEquals(beforeFailure, doc.text());
	}

	@Test
	void strictDialectRejectsCommentsAndNonFiniteFloatsOnWrite() {
		JsonDocument strict = JsonEdit.parse("{\"a\": 1}").document();
		assertThrows(EditException.class, () -> strict.setComment(DocPath.of("a"), "nope"));
		assertThrows(EditException.class, () -> strict.set(DocPath.of("a"), Value.floating(Double.NaN)));
		assertThrows(EditException.class, () -> strict.set(DocPath.of("a"), Value.floating(Double.POSITIVE_INFINITY)));
		assertEquals("{\"a\": 1}", strict.textString());
	}

	@Test
	void sourceTextKeepsItsSpellingWithinTheDialect() {
		JsonDocument doc = JsonEdit.parse("{\"text\": \"\\u0027x\", \"rate\": 0.80, \"list\": [ 1,2 ]}").document();
		String before = doc.textString();
		for (String key : doc.tree().members().keySet()) doc.setSource(DocPath.of(key), doc.source(DocPath.of(key)));
		assertEquals(before, doc.textString());

		doc.setSource(DocPath.of("rate"), "1.50");
		doc.setSource(DocPath.of("list"), "['a', /* b */ 'c',]"); // JSON5 text is respelled for a strict document
		assertEquals("{\"text\": \"\\u0027x\", \"rate\": 1.50, \"list\": [\"a\", \"c\"]}", doc.textString());
		assertThrows(EditException.class, () -> doc.setSource(DocPath.of("rate"), "1, \"b\": 2"));
	}

	@Test
	void reconcilingEveryElementAwayKeepsTheListLayout() {
		JsonDocument doc = JsonEdit.parse("{\n  \"packs\": [\n    \"a\",\n    \"b\"\n  ]\n}\n").document();
		doc.reconcile(Value.obj().put("packs", Value.arr(Value.str("c"), Value.str("d"))), ReconcilePolicy.SYNC);
		assertEquals("{\n  \"packs\": [\n    \"c\",\n    \"d\"\n  ]\n}\n", doc.textString());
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
		doc.arrayInsert(DocPath.root(), ((Value.Arr) doc.rootValue()).size(), Value.str("b"));
		return doc.textString();
	}

	@Test
	void docSchemaAndValueReaderWorkEndToEndWithJsonDocument() {
		DocSchema schema = DocSchema.builder()
				.banner("Mod config")
				.field(DocPath.of("enabled"), Value.bool(true), "toggle feature")
				.field(DocPath.of("nullable"), Value.nil(), "optional value")
				.field(DocPath.of("nested", "port"), Value.integer(25565))
				.build();

		byte[] canonical = schema.canonical(JsonEdit::canonical);
		JsonDocument doc = JsonEdit.parseAuto(canonical).document();
		assertTrue(doc.dialect().comments());

		ValueReader reader = doc.reader();
		assertTrue(reader.requireBool("enabled"));
		assertTrue(reader.isNull("nullable"));
		assertEquals(25565, reader.requireTable("nested").requireInt("port"));
		assertTrue(reader.unknownKeys().isEmpty());

		// Strict canonical omits comments
		String strictOut = new String(
				JsonEdit.canonical(schema.defaultTree(), Comments.NONE, JsonDialect.STRICT), StandardCharsets.UTF_8);
		assertTrue(JsonEdit.parse(strictOut, JsonDialect.STRICT).isOk());
		assertFalse(strictOut.contains("//"));
	}
}
