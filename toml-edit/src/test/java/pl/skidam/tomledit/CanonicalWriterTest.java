package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Random;

import org.junit.jupiter.api.Test;

class CanonicalWriterTest {

	@Test
	void automodpackServerShapeIsCleanAndRoundTrips() {
		Value.Obj mainGroup = Value.obj()
				.put("description", Value.str("Core modpack files"))
				.put("selection", Value.str("REQUIRED"))
				.put("from-server", Value.arr(
						Value.str("mods/*.jar"),
						Value.str("kubejs/**"),
						Value.str("C:\\Users\\admin\\mods")))
				.put("exclude", Value.arr(
						Value.str("**/.*"),
						Value.str("**/*.{tmp,disabled,bak}")));

		Value.Obj modpack = Value.obj()
				.put("name", Value.str("My Pack"))
				.put("General", Value.obj().put("main", mainGroup));

		Value.Obj root = Value.obj()
				.put("modpack-host", Value.bool(true))
				.put("modpack", modpack)
				.put("bind-port", Value.integer(-1));

		Comments comments = Comments.builder()
				.banner("AutoModpack configuration")
				.put(DocPath.of("bind-port"), "Server bind port")
				.put(DocPath.of("modpack", "General", "main", "from-server"), "extra paths from the server root")
				.build();

		byte[] bytes = TomlEdit.canonical(root, comments);
		String text = new String(bytes, StandardCharsets.UTF_8);

		// Root keys emitted before [modpack], even though modpack was inserted earlier
		assertTrue(text.indexOf("bind-port = -1") < text.indexOf("[modpack]"), text);
		// Intermediate empty [modpack.General] skipped
		assertFalse(text.contains("[modpack.General]\n"), text);
		assertTrue(text.contains("[modpack.General.main]\n"), text);
		// Nested comment emitted above nested key
		assertTrue(text.contains("# extra paths from the server root\nfrom-server = "), text);
		// Windows path uses literal single quotes
		assertTrue(text.contains("'C:\\Users\\admin\\mods'"), text);

		ParseResult<TomlDocument> parsed = TomlEdit.parse(bytes);
		assertTrue(parsed.isOk(), () -> parsed.error().toString());
		assertEquals(root, parsed.document().tree());

		// Stability: canonical(parse(canonical(t))) == canonical(t)
		byte[] again = TomlEdit.canonical(parsed.document().tree(), comments);
		assertArrayEquals(bytes, again);
	}

	@Test
	void temporalsEmitExplicitSecondsForToml100Compatibility() {
		Value.Obj root = Value.obj()
				.put("t", Value.localTime(LocalTime.of(14, 15)))
				.put("dt", Value.localDateTime(LocalDateTime.of(2025, 12, 18, 14, 15)))
				.put("odt", Value.offsetDateTime(OffsetDateTime.of(2025, 12, 18, 14, 15, 0, 0, ZoneOffset.UTC)))
				.put("d", Value.localDate(LocalDate.of(2025, 12, 18)));

		String text = new String(TomlEdit.canonical(root), StandardCharsets.UTF_8);
		assertTrue(text.contains("t = 14:15:00\n"), text);
		assertTrue(text.contains("dt = 2025-12-18T14:15:00\n"), text);
		assertTrue(text.contains("odt = 2025-12-18T14:15:00Z\n"), text);
		assertTrue(text.contains("d = 2025-12-18\n"), text);
		assertEquals(root, TomlEdit.parse(text.getBytes(StandardCharsets.UTF_8)).document().tree());
	}

	@Test
	void rejectsCyclicTablesArraysSurrogatesAndUnrepresentableTemporals() {
		Value.Obj self = Value.obj();
		self.put("loop", self);
		assertThrows(EditException.class, () -> TomlEdit.canonical(self));

		Value.Arr arr = Value.arr();
		arr.add(arr);
		Value.Obj root = Value.obj().put("a", arr);
		assertThrows(EditException.class, () -> TomlEdit.canonical(root));

		Value.Obj badSurrogate = Value.obj().put("s", Value.str("a\uD800b"));
		assertThrows(EditException.class, () -> TomlEdit.canonical(badSurrogate));
		assertThrows(EditException.class, () -> TomlEdit.canonicalString(badSurrogate));

		Value.Obj ok = Value.obj().put("k", Value.integer(1));
		assertEquals("k = 1\n", TomlEdit.canonicalString(ok));
		assertEquals("# doc\nk = 1\n", TomlEdit.canonicalString(ok, Comments.builder().put(DocPath.of("k"), "doc").build()));

		assertThrows(EditException.class, () -> Value.localDate(LocalDate.of(12345, 1, 1)));
		assertThrows(EditException.class, () -> Value.localDate(LocalDate.of(12345, 1, 1), "12345-01-01"));

		OffsetDateTime badOdt = OffsetDateTime.of(2025, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHoursMinutesSeconds(5, 30, 30));
		assertThrows(EditException.class, () -> Value.offsetDateTime(badOdt));
		assertThrows(EditException.class, () -> Value.offsetDateTime(badOdt, "raw"));
	}

	@Test
	void sectionCommentOnAnImplicitTableRidesAboveTheFirstNestedHeader() {
		Value.Obj root = Value.obj()
				.put("modpack", Value.obj().put("name", Value.str("Pack")))
				.put("groups", Value.obj().put("main", Value.obj().put("selection", Value.str("REQUIRED"))));
		Comments comments = Comments.builder()
				.put(DocPath.of("groups"), "Each group maps 1:1 to host-modpack/<id>/.")
				.build();

		byte[] bytes = TomlEdit.canonical(root, comments);
		String text = new String(bytes, StandardCharsets.UTF_8);

		assertFalse(text.contains("[groups]\n"), "a comment alone must not force an empty header:\n" + text);
		assertTrue(text.contains("# Each group maps 1:1 to host-modpack/<id>/.\n[groups.main]\n"), text);

		ParseResult<TomlDocument> parsed = TomlEdit.parse(bytes);
		assertTrue(parsed.isOk(), () -> parsed.error().toString());
		assertEquals(root, parsed.document().tree());
		assertArrayEquals(bytes, TomlEdit.canonical(parsed.document().tree(), comments));
	}

	@Test
	void commentsOnNestedImplicitTablesStayInOrderAboveTheFirstRealHeader() {
		Value.Obj root = Value.obj()
				.put("a", Value.obj()
						.put("b", Value.obj()
								.put("items", Value.arr(Value.obj().put("x", Value.integer(1))))));
		Comments comments = Comments.builder()
				.put(DocPath.of("a"), "a doc")
				.put(DocPath.of("a", "b"), "b doc")
				.build();

		String text = new String(TomlEdit.canonical(root, comments), StandardCharsets.UTF_8);

		assertEquals("# a doc\n# b doc\n[[a.b.items]]\nx = 1\n", text);
	}

	@Test
	void preservesSectionDeclarationOrderAcrossTablesAndArraysOfTables() {
		Value.Obj root = Value.obj()
				.put("first", Value.obj().put("a", Value.integer(1)))
				.put("items", Value.arr(Value.obj().put("x", Value.integer(2))))
				.put("last", Value.obj().put("b", Value.integer(3)));
		String text = new String(TomlEdit.canonical(root), StandardCharsets.UTF_8);
		int iFirst = text.indexOf("[first]");
		int iItems = text.indexOf("[[items]]");
		int iLast = text.indexOf("[last]");
		assertTrue(iFirst >= 0 && iFirst < iItems && iItems < iLast, text);
	}

	@Test
	void ignoresInvalidSourceLiteralMetadataWhenWritingCanonical() {
		Value.Obj root = Value.obj()
				.put("x", Value.floating(1.5, "not_valid_toml"))
				.put("n", Value.integer(42, "bad_literal"));
		byte[] bytes = TomlEdit.canonical(root);
		ParseResult<TomlDocument> parsed = TomlEdit.parse(bytes);
		assertTrue(parsed.isOk(), () -> parsed.error().toString());
		assertEquals(root, parsed.document().tree());
	}

	@Test
	void randomTreesRoundTripAndStabilize() {
		Random rng = new Random(0x5EED_110L);
		for (int i = 0; i < 200; i++) {
			int iter = i;
			Value.Obj tree = randomTable(rng, 0);
			byte[] once = TomlEdit.canonical(tree);
			ParseResult<TomlDocument> parsed = TomlEdit.parse(once);
			assertTrue(parsed.isOk(), () -> "seed iter " + iter + " failed: " + parsed.error() + "\n" + new String(once, StandardCharsets.UTF_8));
			assertEquals(tree, parsed.document().tree(), () -> "seed iter " + iter + " tree mismatch:\n" + new String(once, StandardCharsets.UTF_8));
			byte[] twice = TomlEdit.canonical(parsed.document().tree());
			assertArrayEquals(once, twice, () -> "seed iter " + iter + " not stable");
		}
	}

	private static Value.Obj randomTable(Random rng, int depth) {
		Value.Obj t = Value.obj();
		int count = rng.nextInt(5);
		for (int i = 0; i < count; i++) {
			String key = randomKey(rng);
			t.put(key, randomValue(rng, depth));
		}
		return t;
	}

	private static String randomKey(Random rng) {
		String[] pool = {"a", "b-1", "k_2", "with space", "with.dot", "", "123", "quote\"k", "uni-\u00e9"};
		return pool[rng.nextInt(pool.length)] + rng.nextInt(4);
	}

	private static Value randomValue(Random rng, int depth) {
		int choice = rng.nextInt(depth >= 2 ? 8 : 10);
		return switch (choice) {
			case 0 -> Value.str(randomString(rng));
			case 1 -> Value.integer(rng.nextLong());
			case 2 -> {
				int f = rng.nextInt(5);
				yield switch (f) {
					case 0 -> Value.floating(Double.NaN);
					case 1 -> Value.floating(Double.POSITIVE_INFINITY);
					case 2 -> Value.floating(Double.NEGATIVE_INFINITY);
					case 3 -> Value.floating(-0.0);
					default -> Value.floating((rng.nextDouble() - 0.5) * 1e6);
				};
			}
			case 3 -> Value.bool(rng.nextBoolean());
			case 4 -> Value.localDate(LocalDate.of(2020 + rng.nextInt(10), 1 + rng.nextInt(12), 1 + rng.nextInt(28)));
			case 5 -> Value.localTime(LocalTime.of(rng.nextInt(24), rng.nextInt(60), rng.nextInt(60), rng.nextBoolean() ? 0 : rng.nextInt(1_000_000_000)));
			case 6 -> Value.localDateTime(LocalDateTime.of(2025, 1 + rng.nextInt(12), 1 + rng.nextInt(28), rng.nextInt(24), rng.nextInt(60)));
			case 7 -> Value.offsetDateTime(OffsetDateTime.of(2025, 6, 15, rng.nextInt(24), rng.nextInt(60), 0, 0, ZoneOffset.ofHours(rng.nextInt(11) - 5)));
			case 8 -> {
				Value.Arr arr = Value.arr();
				int n = rng.nextInt(4);
				boolean allTables = rng.nextBoolean();
				for (int i = 0; i < n; i++) {
					arr.add(allTables ? randomTable(rng, depth + 1) : randomValue(rng, depth + 1));
				}
				yield arr;
			}
			default -> randomTable(rng, depth + 1);
		};
	}

	private static String randomString(Random rng) {
		String[] pool = {
				"", "hello", "mods/*.jar", "**/*.{tmp,disabled,bak}",
				"C:\\Users\\test\\file", "line1\nline2", "has 'single' and \"double\"",
				"tab\there", "ctrl\u0007bell", "emoji \uD83D\uDE80"
		};
		return pool[rng.nextInt(pool.length)];
	}
}
