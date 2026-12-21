package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class ModelContractTest {

	@Test
	void configPathValidatesSegmentsAndPreservesDots() {
		DocPath path = DocPath.of("modpack", "v1.2", 0, "from-server");
		assertEquals(4, path.size());
		assertFalse(path.isRoot());
		assertEquals(new DocPath.Segment.Key("from-server"), path.last());
		assertEquals(DocPath.of("modpack", "v1.2", 0), path.parent());
		assertTrue(path.startsWith(DocPath.of("modpack", "v1.2")));
		assertFalse(path.startsWith(DocPath.of("modpack", "v1")));
		assertEquals("$.modpack.\"v1.2\"[0].from-server", path.toString());

		assertTrue(DocPath.root().isRoot());
		assertEquals(0, DocPath.root().size());
		assertThrows(IllegalArgumentException.class, () -> DocPath.root().parent());
		assertThrows(IllegalArgumentException.class, () -> DocPath.root().last());
		assertThrows(IllegalArgumentException.class, () -> DocPath.of());
		assertThrows(IllegalArgumentException.class, () -> DocPath.of("a", -1));
		assertThrows(IllegalArgumentException.class, () -> DocPath.of("a", 1.5));
		assertThrows(NullPointerException.class, () -> DocPath.of("a", (Object) null));
		assertThrows(NullPointerException.class, () -> TomlEdit.parse((byte[]) null));
		assertThrows(NullPointerException.class, () -> TomlEdit.parse((String) null));
	}

	@Test
	void tomlValueEqualityIgnoresNumericAndTemporalLiteralSpelling() {
		Value.Int hex = Value.integer(16, "0x10");
		Value.Int dec = Value.integer(16, "1_6");
		assertEquals(hex, dec);
		assertEquals(hex.hashCode(), dec.hashCode());
		assertEquals("0x10", hex.literal());

		Value.Float f1 = Value.floating(1.5, "1.50");
		Value.Float f2 = Value.floating(1.5, "1.5");
		assertEquals(f1, f2);
		assertEquals(f1.hashCode(), f2.hashCode());

		Value.Float nan1 = Value.floating(Double.NaN, "nan");
		Value.Float nan2 = Value.floating(Double.longBitsToDouble(0x7ff8000000000001L), "+nan");
		assertEquals(nan1, nan2);
		assertEquals(nan1.hashCode(), nan2.hashCode());

		assertNotEquals(Value.floating(0.0, "0.0"), Value.floating(-0.0, "-0.0"));

		OffsetDateTime odt = OffsetDateTime.of(2025, 12, 18, 10, 0, 0, 0, ZoneOffset.UTC);
		assertEquals(Value.offsetDateTime(odt, "2025-12-18T10:00:00Z"),
				Value.offsetDateTime(odt, "2025-12-18 10:00:00+00:00"));
		LocalDateTime ldt = LocalDateTime.of(2025, 12, 18, 10, 0);
		assertEquals(Value.localDateTime(ldt, "2025-12-18T10:00"),
				Value.localDateTime(ldt, "2025-12-18T10:00:00"));
		LocalDate ld = LocalDate.of(2025, 12, 18);
		assertEquals(Value.localDate(ld), Value.localDate(ld, "2025-12-18"));
		LocalTime lt = LocalTime.of(14, 15);
		assertEquals(Value.localTime(lt, "14:15"), Value.localTime(lt, "14:15:00"));
	}

	@Test
	void tableAndArrayAccessorsAndNullGuards() {
		Value.Obj table = Value.obj()
				.put("name", Value.str("pack"))
				.put("port", Value.integer(25565))
				.put("ratio", Value.floating(0.5))
				.put("enabled", Value.bool(true))
				.put("items", Value.arr(Value.str("a"), Value.str("b")));

		assertEquals(Optional.of("pack"), table.getString("name"));
		assertEquals(Optional.of(25565L), table.getLong("port"));
		assertEquals(Optional.of(0.5), table.getDouble("ratio"));
		assertEquals(Optional.of(true), table.getBoolean("enabled"));
		assertEquals(2, table.getArray("items").orElseThrow().size());
		assertEquals(Optional.empty(), table.getString("port"));
		assertEquals(List.of("name", "port", "ratio", "enabled", "items"), List.copyOf(table.members().keySet()));

		assertThrows(NullPointerException.class, () -> table.put(null, Value.bool(true)));
		assertThrows(NullPointerException.class, () -> table.put("k", null));
		assertThrows(UnsupportedOperationException.class, () -> table.members().put("x", Value.bool(false)));

		// Mutation, path lookup, Iterable factory, and deep copy
		Value.Obj nested = Value.obj().put("outer", Value.obj().put("list",
				Value.arr(List.of(Value.str("x"), Value.str("y")))));
		assertEquals(Value.str("y"), nested.get(DocPath.of("outer", "list", 1)));
		assertEquals(nested, nested.get(DocPath.root()));
		assertEquals(null, nested.get(DocPath.of("outer", "list", 5)));
		assertEquals(null, nested.get(DocPath.of("missing", "x")));

		Value.Obj cloned = nested.copy();
		Value.Arr arr = cloned.getObject("outer").orElseThrow().getArray("list").orElseThrow();
		assertEquals(Value.str("x"), arr.set(0, Value.str("z")));
		assertEquals(Value.str("y"), arr.remove(1));
		assertEquals(Value.str("x"), nested.get(DocPath.of("outer", "list", 0)));
		assertEquals(2, nested.getObject("outer").orElseThrow().getArray("list").orElseThrow().size());
		assertEquals(Value.integer(25565), table.remove("port"));
		assertFalse(table.containsKey("port"));
		assertEquals(null, table.remove("port"));

		Value.Obj cyclic = Value.obj();
		cyclic.put("self", cyclic);
		assertThrows(EditException.class, cyclic::copy);
	}

	@Test
	void commentsSupportArbitraryPathsAndBanner() {
		DocPath rootKey = DocPath.of("bind-port");
		DocPath nestedKey = DocPath.of("modpack", "General", "main", "from-server");
		Comments comments = Comments.builder()
				.banner("AutoModpack configuration")
				.put(rootKey, "Server bind port")
				.put(nestedKey, "Extra paths from the server root")
				.build();

		assertEquals("AutoModpack configuration", comments.banner());
		assertEquals(Optional.of("Server bind port"), comments.get(rootKey));
		assertEquals(Optional.of("Extra paths from the server root"), comments.get(nestedKey));
		assertEquals(Optional.empty(), comments.get(DocPath.of("missing")));
		assertThrows(UnsupportedOperationException.class, () -> comments.byPath().put(DocPath.of("x"), "y"));
	}

	@Test
	void parseErrorContract() {
		ParseError err = new ParseError(ErrorKind.UNEXPECTED_TOKEN, "expected '='", 3, 7, 42);
		ParseResult<TomlDocument> failed = ParseResult.err(err);
		assertFalse(failed.isOk());
		assertEquals(err, failed.error());
		assertThrows(IllegalStateException.class, failed::document);
		assertTrue(err.toString().contains("line 3:7"));
	}
}
