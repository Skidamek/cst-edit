package pl.skidam.jsonedit;

import pl.skidam.cstedit.ErrorKind;
import pl.skidam.cstedit.ParseResult;
import pl.skidam.cstedit.Value;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class JsonParserAndDialectTest {

	@Test
	void strictJsonRejectsNonStandardSyntaxWithPositionedErrors() {
		assertFails(JsonEdit.parse("// comment\n{}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("/* block */ {}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("{\"a\": 1,}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("[1, 2,]", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("{'a': 1}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("{a: 1}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("{\"a\": +1}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("{\"a\": .5}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("{\"a\": 0x10}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("{\"a\": Infinity}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("{\"a\": NaN}", JsonDialect.STRICT), ErrorKind.UNSUPPORTED_SYNTAX);
		assertFails(JsonEdit.parse("{\"a\": 01}", JsonDialect.STRICT), ErrorKind.INVALID_NUMBER);
		assertFails(JsonEdit.parse("{\"a\": 1.}", JsonDialect.STRICT), ErrorKind.INVALID_NUMBER);
		assertFails(JsonEdit.parse("{\"a\": 1, \"a\": 2}", JsonDialect.STRICT), ErrorKind.DUPLICATE_KEY);
		assertFails(JsonEdit.parse("{\"a\": \"\n\"}", JsonDialect.STRICT), ErrorKind.UNTERMINATED_STRING);
		assertFails(JsonEdit.parse("{\"a\": \"\u0001\"}", JsonDialect.STRICT), ErrorKind.CONTROL_CHARACTER);
		assertFails(JsonEdit.parse(new byte[] {(byte) 0xFF, (byte) 0xFE}, JsonDialect.STRICT), ErrorKind.INVALID_UTF8);
		assertFails(JsonEdit.parse("\"\uD800\"", JsonDialect.STRICT), ErrorKind.INVALID_UTF8);
	}

	@Test
	void strictJsonSupportsAllRootValueKindsAndByteExactRoundtrip() {
		String[] samples = {
			"{}",
			"[]",
			"{\"a\":1,\"b\":[true,false,null,\"hi\\u0020\\uD83D\\uDE00\",-3.14e+2]}",
			"[1, 2, 3]",
			"\"hello\"",
			"42",
			"true",
			"null"
		};
		for (String s : samples) {
			byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
			ParseResult<JsonDocument> res = JsonEdit.parse(bytes);
			assertTrue(res.isOk(), () -> "failed: " + s + " -> " + res.error());
			assertArrayEquals(bytes, res.document().bytes());
		}
	}

	@Test
	void json5ParsesAllExtensionsAndRoundtripsByteExact() {
		String json5 = """
				{
				  // unquoted key + single quote
				  unquoted: 'and you can quote me on that',
				  singleQuotes: 'I can use "double quotes" here',
				  lineBreaks: "Look, Mom! \\
				No \\\\n's!",
				  hexadecimal: 0xdecaf,
				  leadingDecimalPoint: .8675309,
				  andTrailing: 8675309.,
				  positiveSign: +1,
				  inf: Infinity,
				  negInf: -Infinity,
				  notANumber: NaN,
				  /* trailing comma */
				  trailingComma: 'in objects',
				  andIn: ['arrays',],
				}
				""";
		byte[] bytes = json5.getBytes(StandardCharsets.UTF_8);
		ParseResult<JsonDocument> res = JsonEdit.parse(bytes, JsonDialect.JSON5);
		assertTrue(res.isOk(), () -> String.valueOf(res.error()));
		JsonDocument doc = res.document();
		assertArrayEquals(bytes, doc.bytes());

		Value.Obj tree = doc.tree();
		assertEquals("and you can quote me on that", tree.getString("unquoted").orElseThrow());
		assertEquals("Look, Mom! No \\n's!", tree.getString("lineBreaks").orElseThrow());
		assertEquals(0xdecafL, tree.getLong("hexadecimal").orElseThrow());
		assertEquals(0.8675309, tree.getDouble("leadingDecimalPoint").orElseThrow());
		assertEquals(8675309.0, tree.getDouble("andTrailing").orElseThrow());
		assertEquals(1L, tree.getLong("positiveSign").orElseThrow());
		assertEquals(Double.POSITIVE_INFINITY, tree.getDouble("inf").orElseThrow());
		assertEquals(Double.NEGATIVE_INFINITY, tree.getDouble("negInf").orElseThrow());
		assertTrue(Double.isNaN(tree.getDouble("notANumber").orElseThrow()));
	}

	@Test
	void parseDetectsTheMinimalDialect() {
		JsonDocument strict = JsonEdit.parse("{\"a\": 1}\n").document();
		assertEquals(JsonDialect.STRICT, strict.dialect());

		JsonDocument commentsOnly = JsonEdit.parse("// note\n{\"a\": 1}\n").document();
		assertTrue(commentsOnly.dialect().comments());
		assertFalse(commentsOnly.dialect().trailingCommas());
		assertFalse(commentsOnly.dialect().unquotedKeys());

		JsonDocument jsonc = JsonEdit.parse("// note\n{\"a\": 1,}\n").document();
		assertTrue(jsonc.dialect().comments());
		assertTrue(jsonc.dialect().trailingCommas());
		assertFalse(jsonc.dialect().singleQuotedStrings());

		JsonDocument json5 = JsonEdit.parse("{foo: 'bar', hex: 0x10,}\n").document();
		assertTrue(json5.dialect().unquotedKeys());
		assertTrue(json5.dialect().singleQuotedStrings());
		assertTrue(json5.dialect().extendedNumbers());
		assertTrue(json5.dialect().trailingCommas());
		assertFalse(json5.dialect().comments());
	}

	@Test
	void nestingDepthOverflowIsRejected() {
		String deep = "[".repeat(300) + "]".repeat(300);
		assertFails(JsonEdit.parse(deep), ErrorKind.NESTING_OVERFLOW);
	}

	private static void assertFails(ParseResult<JsonDocument> res, ErrorKind expected) {
		assertFalse(res.isOk(), "expected failure " + expected);
		assertEquals(expected, res.error().kind(), () -> "got: " + res.error());
	}
}
