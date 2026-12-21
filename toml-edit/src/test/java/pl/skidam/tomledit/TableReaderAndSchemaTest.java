package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ValueReaderAndSchemaTest {
	enum Mode {
		HOLEPUNCH,
		MY_MODE,
		HTTP
	}

	enum MixedMode {
		Camel_Case
	}

	private static Document doc(String src) {
		return TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
	}

	private static String text(Document doc) {
		return new String(doc.text(), StandardCharsets.UTF_8);
	}

	@Test
	void readsTypedValuesAndTracksUnknownKeysRecursively() {
		String src = """
				host = true
				unknown-root = 123

				[network]
				port = 25565
				mode = "my-mode"
				rate = 1.5
				extra-net = "ignored"

				[[groups]]
				name = "main"
				files = ['mods/*.jar', 'kubejs/**']
				stray = true

				[[groups]]
				name = "shaders"
				files = ['shaderpacks/**']
				""";

		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
		ValueReader root = ValueReader.of(doc.tree());

		assertTrue(root.bool("host", false));

		ValueReader net = root.table("network").orElseThrow();
		assertEquals(25565, net.intVal("port", -1, -1, 65535));
		assertEquals(Mode.MY_MODE, net.enumVal("mode", Mode.class, Mode.HOLEPUNCH));
		assertEquals(1.5, net.doubleVal("rate", 0.0, 0.0, 10.0));
		// Second lookup returns same child reader so consumed keys accumulate
		assertTrue(root.table("network").orElseThrow().has("port"));

		// Missing optional table returns empty reader without adding unknown keys
		ValueReader missing = root.tableOrEmpty("absent");
		assertEquals(42, missing.intVal("x", 42));

		List<ValueReader> groups = root.tableListOrEmpty("groups");
		assertEquals(2, groups.size());
		assertEquals("main", groups.get(0).requireString("name"));
		assertEquals(List.of("mods/*.jar", "kubejs/**"), groups.get(0).stringList("files", List.of()));
		assertEquals("shaders", groups.get(1).requireString("name"));
		assertEquals(Set.of("shaderpacks/**"), groups.get(1).stringSet("files", Set.of()));

		assertEquals(
				List.of(
						DocPath.of("unknown-root"),
						DocPath.of("network", "extra-net"),
						DocPath.of("groups", 0, "stray")),
				root.unknownKeys());
	}

	@Test
	void validatesTypesBoundsEnumsAndElementPaths() {
		String src = """
				big = 999999999999
				port = 70000
				nan-val = nan
				mode = "bogus"
				bad-list = ["ok", 42]
				not-a-table = "oops"
				""";

		ValueReader r = ValueReader.of(TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document().tree());

		ValidationException overflow = assertThrows(ValidationException.class, () -> r.intVal("big"));
		assertEquals(DocPath.of("big"), overflow.path());
		assertEquals(999999999999L, r.longVal("big", 0L));

		ValidationException portErr = assertThrows(ValidationException.class, () -> r.intVal("port", -1, -1, 65535));
		assertEquals(DocPath.of("port"), portErr.path());

		ValidationException nanErr = assertThrows(ValidationException.class, () -> r.doubleVal("nan-val", 0.0, 0.0, 1.0));
		assertEquals(DocPath.of("nan-val"), nanErr.path());

		ValidationException enumErr = assertThrows(ValidationException.class, () -> r.enumVal("mode", Mode.class));
		assertEquals(DocPath.of("mode"), enumErr.path());
		assertTrue(enumErr.getMessage().contains("HOLEPUNCH"));

		ValidationException elemErr = assertThrows(ValidationException.class, () -> r.stringList("bad-list"));
		assertEquals(DocPath.of("bad-list", 1), elemErr.path());

		ValidationException tblErr = assertThrows(ValidationException.class, () -> r.tableOrEmpty("not-a-table"));
		assertEquals(DocPath.of("not-a-table"), tblErr.path());

		ValidationException reqErr = assertThrows(ValidationException.class, () -> r.requireInt("missing"));
		assertEquals(DocPath.of("missing"), reqErr.path());
	}

	@Test
	void readsTemporalsAndLongLists() {
		String src = """
				odt = 2026-05-01T10:20:30Z
				ldt = 2026-05-01T10:20:30
				ld = 2026-05-01
				lt = 10:20:30
				nums = [1, 2, 3]
				""";

		ValueReader r = ValueReader.of(TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document().tree());
		assertEquals(OffsetDateTime.of(2026, 5, 1, 10, 20, 30, 0, ZoneOffset.UTC), r.offsetDateTime("odt").orElseThrow());
		assertEquals(LocalDateTime.of(2026, 5, 1, 10, 20, 30), r.localDateTime("ldt").orElseThrow());
		assertEquals(LocalDate.of(2026, 5, 1), r.localDate("ld").orElseThrow());
		assertEquals(LocalTime.of(10, 20, 30), r.localTime("lt").orElseThrow());
		assertEquals(List.of(1L, 2L, 3L), r.longList("nums").orElseThrow());
		assertTrue(r.unknownKeys().isEmpty());
	}

	@Test
	void schemaGeneratesCanonicalAndConvergesExistingDocumentsLosslessly() {
		DocSchema schema = DocSchema.builder()
				.banner("AutoModpack server configuration")
				.field(DocPath.of("modpack-host"), Value.bool(true))
				.comment(DocPath.of("network"), "Network settings")
				.field(DocPath.of("network", "bind-port"), Value.integer(-1), "port to bind; -1 uses default")
				.field(DocPath.of("network", "validate-secrets"), Value.bool(true), "require login-issued secret")
				.build();

		// 1. Fresh canonical output contains banner, section comment, and field comments
		String fresh = new String(schema.canonical(TomlEdit::canonical), StandardCharsets.UTF_8);
		assertTrue(fresh.startsWith("# AutoModpack server configuration\n"));
		assertTrue(fresh.contains("# Network settings\n[network]\n"));
		assertTrue(fresh.contains("# port to bind; -1 uses default\nbind-port = -1\n"));

		// 2. Mutating defaultTree() does not corrupt schema
		Value.Obj copy = schema.defaultTree();
		copy.put("modpack-host", Value.bool(false));
		assertEquals(Value.bool(true), schema.defaultTree().get("modpack-host"));

		// 3. Existing hand-edited doc: user comment & value survive, missing field is materialized with its comment
		String existing = """
				# user header
				modpack-host = true

				[network]
				bind-port = 25566 # user port
				""";
		Document doc = TomlEdit.parse(existing.getBytes(StandardCharsets.UTF_8)).document();
		Value.Obj model = doc.tree();
		model.put("modpack-host", Value.bool(false));

		schema.apply(doc, model, ReconcilePolicy.SYNC);
		String updated = new String(doc.text(), StandardCharsets.UTF_8);

		assertTrue(updated.contains("# user header\nmodpack-host = false\n"));
		assertTrue(updated.contains("bind-port = 25566 # user port\n"));
		assertTrue(updated.contains("# require login-issued secret\nvalidate-secrets = true\n"));
	}

	@Test
	void scopedSubSchemaDocumentsAndEnsuresDynamicTables() {
		DocSchema groupSchema = DocSchema.builder()
				.field(DocPath.of("selection"), Value.str("OPTIONAL"), "REQUIRED, RECOMMENDED, or OPTIONAL")
				.field(DocPath.of("from-server"), Value.arr(Value.str("mods/*.jar")), "extra paths from server root")
				.build();

		String src = """
				[modpack.General.main]
				selection = "REQUIRED"
				""";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
		DocPath mainPath = DocPath.of("modpack", "General", "main");
		groupSchema.ensureDefaults(doc, mainPath);

		String updated = new String(doc.text(), StandardCharsets.UTF_8);
		assertTrue(updated.contains("selection = \"REQUIRED\""));
		assertTrue(updated.contains("# extra paths from server root\nfrom-server = "));
		assertEquals("extra paths from server root", doc.attachedComment(mainPath.appended("from-server")).orElseThrow());
		assertEquals(
				List.of("mods/*.jar"),
				ValueReader.of(doc.tree()).table("modpack").orElseThrow()
						.table("General").orElseThrow()
						.table("main").orElseThrow()
						.stringList("from-server").orElseThrow());

		Comments.Builder cb = Comments.builder();
		groupSchema.addCommentsTo(cb, mainPath);
		Comments comments = cb.build();
		assertEquals("REQUIRED, RECOMMENDED, or OPTIONAL", comments.get(mainPath.appended("selection")).orElseThrow());
	}

	@Test
	void schemaRejectsRootOrIndexedPaths() {
		DocSchema.Builder b = DocSchema.builder();
		assertThrows(IllegalArgumentException.class, () -> b.field(DocPath.root(), Value.bool(true)));
		assertThrows(IllegalArgumentException.class, () -> b.field(DocPath.of("groups", 0, "name"), Value.str("x")));
		assertThrows(IllegalArgumentException.class, () -> b.comment(DocPath.of("groups", 0), "bad"));
	}

	@Test
	void schemaEnsureDefaultsAndApplyAreAtomicOnFailure() {
		DocSchema schema = DocSchema.builder()
				.field(DocPath.of("added-first"), Value.bool(true), "should roll back")
				.field(DocPath.of("scalar", "child"), Value.integer(1))
				.build();

		String src = "keep = 1\nscalar = 42\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
		byte[] before = doc.text();

		assertThrows(EditException.class, () -> schema.ensureDefaults(doc));
		assertArrayEquals(before, doc.text());

		Value.Obj model = doc.tree();
		model.put("keep", Value.integer(2));
		assertThrows(EditException.class, () -> schema.apply(doc, model, ReconcilePolicy.SYNC));
		assertArrayEquals(before, doc.text());
	}

	@Test
	void temporalTwoArgConstructorsEnforceValidationAndRequireDoubleChecksBounds() {
		assertThrows(EditException.class, () -> Value.localDate(LocalDate.of(12345, 1, 1), "12345-01-01"));
		assertThrows(EditException.class, () -> Value.localDateTime(LocalDateTime.of(12345, 1, 1, 0, 0), "12345-01-01T00:00:00"));
		assertThrows(EditException.class, () -> Value.offsetDateTime(OffsetDateTime.of(2025, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHoursMinutesSeconds(1, 0, 30)), "2025-01-01T00:00:00+01:00"));

		ValueReader r = ValueReader.of(TomlEdit.parse("rate = 1.5\nbad = nan\n".getBytes(StandardCharsets.UTF_8)).document().tree());
		assertEquals(1.5, r.requireDouble("rate", 0.0, 2.0));
		assertThrows(ValidationException.class, () -> r.requireDouble("rate", 2.0, 5.0));
		assertThrows(ValidationException.class, () -> r.requireDouble("bad", 0.0, 5.0));
		assertThrows(ValidationException.class, () -> r.requireDouble("missing", 0.0, 5.0));
	}

	@Test
	void tableMapPreservesDeclarationOrderTracksUnknownKeysAndRejectsNonTables() {
		String src = """
				[groups.z]
				selection = "REQUIRED"
				extra-z = 1

				[groups.a]
				selection = "OPTIONAL"
				""";
		ValueReader root = ValueReader.of(TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document().tree());
		Map<String, ValueReader> groups = root.tableMapOrEmpty("groups");
		assertEquals(List.of("z", "a"), List.copyOf(groups.keySet()));
		assertEquals("REQUIRED", groups.get("z").requireString("selection"));
		assertEquals("OPTIONAL", groups.get("a").requireString("selection"));
		assertEquals(List.of(DocPath.of("groups", "z", "extra-z")), root.unknownKeys());
		assertTrue(root.tableMap("missing").isEmpty());

		String invalid = """
				[groups]
				bad = "not-a-table"
				""";
		ValueReader badRoot = ValueReader.of(TomlEdit.parse(invalid.getBytes(StandardCharsets.UTF_8)).document().tree());
		ValidationException err = assertThrows(ValidationException.class, () -> badRoot.tableMap("groups"));
		assertEquals(DocPath.of("groups", "bad"), err.path());

		// [[groups]] arrays of tables are a different shape and are rejected by tableMap.
		ValueReader aotRoot = ValueReader.of(TomlEdit.parse("[[groups]]\nx = 1\n".getBytes(StandardCharsets.UTF_8)).document().tree());
		ValidationException aotErr = assertThrows(ValidationException.class, () -> aotRoot.tableMap("groups"));
		assertEquals(DocPath.of("groups"), aotErr.path());

		// Inline tables expose the same map shape.
		ValueReader inlineRoot = ValueReader.of(TomlEdit.parse("groups = { a = { selection = \"X\" } }\n".getBytes(StandardCharsets.UTF_8)).document().tree());
		Map<String, ValueReader> inlineGroups = inlineRoot.tableMapOrEmpty("groups");
		assertEquals(List.of("a"), List.copyOf(inlineGroups.keySet()));
		assertEquals("X", inlineGroups.get("a").requireString("selection"));
		assertTrue(inlineRoot.unknownKeys().isEmpty());
	}

	@Test
	void dynamicTableReconcilesAddsSparselyDeletesAndRollsBackAtomically() {
		DocSchema groupSchema = DocSchema.builder()
				.field(DocPath.of("selection"), Value.str("OPTIONAL"), "player selection policy")
				.build();
		DocSchema schema = DocSchema.builder()
				.field(DocPath.of("enabled"), Value.bool(true))
				.dynamicTable(DocPath.of("groups"), groupSchema)
				.build();

		String src = "# header\r\nenabled = true\r\n\r\n[groups.main]\r\nselection = \"REQUIRED\" # keep\r\ncustom-note = \"stay\"\r\n\r\n[groups.legacy]\r\nselection = \"OPTIONAL\"\r\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();

		Value.Obj model = Value.obj()
				.put("enabled", Value.bool(true))
				.put("groups", Value.obj()
						.put("main", Value.obj().put("description", Value.str("Core pack")).put("selection", Value.str("REQUIRED")))
						.put("shaders", Value.obj().put("selection", Value.str("RECOMMENDED"))));

		schema.apply(doc, model, ReconcilePolicy.INSERT_ONLY);
		String afterInsertOnly = new String(doc.text(), StandardCharsets.UTF_8);
		assertTrue(afterInsertOnly.contains("[groups.shaders]\r\n# player selection policy\r\nselection = \"RECOMMENDED\""), afterInsertOnly);
		assertTrue(afterInsertOnly.contains("description = \"Core pack\""), afterInsertOnly);
		assertTrue(afterInsertOnly.contains("custom-note = \"stay\""), afterInsertOnly);
		assertTrue(afterInsertOnly.contains("[groups.legacy]"), afterInsertOnly);

		schema.apply(doc, model, ReconcilePolicy.SYNC);
		String afterSync = new String(doc.text(), StandardCharsets.UTF_8);
		assertTrue(afterSync.contains("# header\r\n"), afterSync);
		assertTrue(afterSync.contains("selection = \"REQUIRED\" # keep\r\n"), afterSync);
		assertTrue(afterSync.contains("[groups.shaders]"), afterSync);
		assertFalse(afterSync.contains("[groups.legacy]"), afterSync);
		assertTrue(afterSync.contains("custom-note = \"stay\""), afterSync);

		// Canonical generation attaches entrySchema comments to declared keys without bloating absent ones.
		String canonical = new String(schema.canonical(model, TomlEdit::canonical), StandardCharsets.UTF_8);
		assertTrue(canonical.contains("# player selection policy\nselection = \"REQUIRED\""), canonical);
		assertTrue(canonical.contains("# player selection policy\nselection = \"RECOMMENDED\""), canonical);

		// Atomicity rollback if a dynamic table target conflicts with a scalar.
		byte[] beforeFail = doc.text();
		Value.Obj badModel = Value.obj().put("enabled", Value.bool(false)).put("groups", Value.str("broken"));
		assertThrows(EditException.class, () -> schema.apply(doc, badModel, ReconcilePolicy.SYNC));
		assertArrayEquals(beforeFail, doc.text());
	}

	@Test
	void dynamicTableMaterializesEntryDefaultsAndCommentsForNewAndExistingEntries() {
		DocSchema entry = DocSchema.builder()
				.comment(DocPath.root(), "group entry")
				.field(DocPath.of("selection"), Value.str("OPTIONAL"), "player selection policy")
				.field(DocPath.of("limits", "max"), Value.integer(10), "max players")
				.build();
		DocSchema schema = DocSchema.builder().dynamicTable(DocPath.of("groups"), entry).build();

		Document doc = doc("[groups.main]\n");
		Value.Obj model = Value.obj().put("groups", Value.obj()
				.put("main", Value.obj())
				.put("new", Value.obj().put("selection", Value.str("REQUIRED"))));

		schema.apply(doc, model, ReconcilePolicy.INSERT_ONLY);
		String out = text(doc);
		assertTrue(out.contains("[groups.main]\n# player selection policy\nselection = \"OPTIONAL\""), out);
		assertTrue(out.contains("# max players\nmax = 10"), out);
		assertTrue(out.contains("# group entry\n[groups.new]"), out);
		assertTrue(out.contains("# player selection policy\nselection = \"REQUIRED\""), out);
		assertTrue(out.contains("# max players\nmax = 10"), out);

		String canonical = new String(schema.canonical(model, TomlEdit::canonical), StandardCharsets.UTF_8);
		assertTrue(canonical.contains("# group entry\n[groups.main]"), canonical);
		assertTrue(canonical.contains("# group entry\n[groups.new]"), canonical);
		assertTrue(canonical.contains("# player selection policy\nselection = \"REQUIRED\""), canonical);
	}

	@Test
	void dynamicTableModelAbsenceLeavesSectionUntouchedAndExplicitEmptyMapPrunes() {
		DocSchema entry = DocSchema.builder().field(DocPath.of("selection"), Value.str("OPTIONAL")).build();
		DocSchema schema = DocSchema.builder().dynamicTable(DocPath.of("groups"), entry).build();

		String src = "[groups.legacy]\nselection = \"X\"\nextra = 1\n";
		Document doc = doc(src);
		schema.apply(doc, Value.obj(), ReconcilePolicy.SYNC);
		assertEquals(src, text(doc));

		schema.apply(doc, Value.obj().put("groups", Value.obj()), ReconcilePolicy.SYNC);
		assertFalse(text(doc).contains("groups.legacy"), text(doc));
	}

	@Test
	void insertOnlyPreservesUserEntriesAndDocumentsTheirMissingDefaults() {
		DocSchema entry = DocSchema.builder()
				.comment(DocPath.root(), "group entry")
				.field(DocPath.of("selection"), Value.str("OPTIONAL"), "player selection policy")
				.build();
		DocSchema schema = DocSchema.builder().dynamicTable(DocPath.of("groups"), entry).build();

		Document doc = doc("[groups.user]\ncustom = 1\n");
		schema.apply(doc, Value.obj().put("groups", Value.obj()), ReconcilePolicy.INSERT_ONLY);
		String out = text(doc);
		assertTrue(out.contains("custom = 1"), out);
		assertTrue(out.contains("# player selection policy\nselection = \"OPTIONAL\""), out);
		assertFalse(out.contains("# group entry"), out);

		schema.apply(doc, Value.obj().put("groups", Value.obj()), ReconcilePolicy.SYNC);
		assertFalse(text(doc).contains("groups.user"), text(doc));
	}

	@Test
	void nestedDynamicTablesReconcileRecursively() {
		DocSchema mod = DocSchema.builder()
				.field(DocPath.of("enabled"), Value.bool(true), "enabled doc")
				.build();
		DocSchema entry = DocSchema.builder().dynamicTable(DocPath.of("mods"), mod).build();
		DocSchema schema = DocSchema.builder().dynamicTable(DocPath.of("groups"), entry).build();

		Document doc = doc("");
		Value.Obj model = Value.obj().put("groups", Value.obj().put("g", Value.obj()
				.put("mods", Value.obj().put("m", Value.obj().put("enabled", Value.bool(false))))));
		schema.apply(doc, model, ReconcilePolicy.SYNC);
		String out = text(doc);
		assertTrue(out.contains("[groups.g.mods.m]"), out);
		assertTrue(out.contains("# enabled doc\nenabled = false"), out);

		Value.Obj pruned = Value.obj().put("groups", Value.obj().put("g", Value.obj()
				.put("mods", Value.obj())));
		schema.apply(doc, pruned, ReconcilePolicy.SYNC);
		assertFalse(text(doc).contains("mods.m"), text(doc));
	}

	@Test
	void canonicalToleratesNonTableDynamicEntries() {
		DocSchema entry = DocSchema.builder()
				.comment(DocPath.root(), "group entry")
				.field(DocPath.of("selection"), Value.str("OPTIONAL"), "player selection policy")
				.build();
		DocSchema schema = DocSchema.builder().dynamicTable(DocPath.of("groups"), entry).build();
		Value.Obj model = Value.obj().put("groups", Value.obj()
				.put("valid", Value.obj().put("selection", Value.str("REQUIRED")))
				.put("bad", Value.integer(1)));

		String canonical = new String(schema.canonical(model, TomlEdit::canonical), StandardCharsets.UTF_8);
		assertTrue(canonical.contains("bad = 1"), canonical);
		assertTrue(canonical.contains("# group entry\n[groups.valid]"), canonical);
	}

	@Test
	void builderRejectsConflictingDynamicTableDeclarations() {
		DocSchema.Builder duplicate = DocSchema.builder().dynamicTable(DocPath.of("groups"));
		assertThrows(IllegalArgumentException.class, () -> duplicate.dynamicTable(DocPath.of("groups")));
		assertThrows(IllegalArgumentException.class, () -> DocSchema.builder()
				.dynamicTable(DocPath.of("groups"))
				.field(DocPath.of("groups", "fixed"), Value.bool(true)));
		assertThrows(IllegalArgumentException.class, () -> DocSchema.builder()
				.field(DocPath.of("groups", "fixed"), Value.bool(true))
				.dynamicTable(DocPath.of("groups")));
		assertThrows(IllegalArgumentException.class, () -> DocSchema.builder()
				.dynamicTable(DocPath.of("groups", "nested"))
				.dynamicTable(DocPath.of("groups")));
		assertThrows(IllegalArgumentException.class, () -> DocSchema.builder()
				.field(DocPath.of("scalar"), Value.bool(true))
				.field(DocPath.of("scalar", "nested"), Value.bool(true)));
		assertDoesNotThrow(() -> DocSchema.builder().comment(DocPath.root(), "sub-schema header").build());
	}

	@Test
	void applyUsesModelValueForMissingDeclaredField() {
		DocSchema schema = DocSchema.builder()
				.field(DocPath.of("x"), Value.integer(1), "x doc")
				.build();
		Document doc = doc("");
		schema.apply(doc, Value.obj().put("x", Value.integer(7)), ReconcilePolicy.SYNC);
		assertTrue(text(doc).contains("# x doc\nx = 7"), text(doc));
	}

	@Test
	void entrySchemaCommentsMaterializeVirtualSectionHeaders() {
		DocSchema entry = DocSchema.builder()
				.comment(DocPath.of("meta"), "meta header")
				.field(DocPath.of("meta", "deep", "x"), Value.integer(1), "x doc")
				.build();
		DocSchema schema = DocSchema.builder().dynamicTable(DocPath.of("groups"), entry).build();
		Document doc = doc("");
		Value.Obj model = Value.obj().put("groups", Value.obj().put("a", Value.obj()
				.put("meta", Value.obj().put("deep", Value.obj().put("x", Value.integer(1))))));

		schema.apply(doc, model, ReconcilePolicy.SYNC);
		String out = text(doc);
		assertTrue(out.contains("# meta header\n[groups.a.meta]"), out);
		assertTrue(out.contains("[groups.a.meta.deep]\n# x doc\nx = 1"), out);
	}

	@Test
	void dynamicTableWithoutEntrySchemaInsertAndSyncsAtNestedPath() {
		DocSchema schema = DocSchema.builder().dynamicTable(DocPath.of("a", "b")).build();
		Document doc = doc("[a]\nkeep = 1\n");
		Value.Obj model = Value.obj().put("a", Value.obj().put("b", Value.obj()
				.put("x", Value.obj().put("v", Value.integer(1)))
				.put("y", Value.obj().put("v", Value.integer(2)))));

		schema.apply(doc, model, ReconcilePolicy.INSERT_ONLY);
		String out = text(doc);
		assertTrue(out.contains("[a]\nkeep = 1"), out);
		assertTrue(out.contains("[a.b.x]\nv = 1"), out);
		assertTrue(out.contains("[a.b.y]\nv = 2"), out);

		Value.Obj pruned = Value.obj().put("a", Value.obj().put("b", Value.obj()
				.put("x", Value.obj().put("v", Value.integer(1)))));
		schema.apply(doc, pruned, ReconcilePolicy.SYNC);
		out = text(doc);
		assertTrue(out.contains("[a.b.x]"), out);
		assertFalse(out.contains("[a.b.y]"), out);
	}

	@Test
	void rawAndConsumeTreatWholeSubtreesAsKnown() {
		String src = """
				[groups.a]
				x = 1
				unknown = 2

				[other]
				y = 3
				z = 4
				""";

		ValueReader consumed = ValueReader.of(doc(src).tree());
		consumed.consume("groups");
		assertEquals(List.of(DocPath.of("other")), consumed.unknownKeys());

		ValueReader raw = ValueReader.of(doc(src).tree());
		assertNotNull(raw.raw("groups"));
		assertEquals(List.of(DocPath.of("other")), raw.unknownKeys());

		ValueReader opened = ValueReader.of(doc(src).tree());
		ValueReader groupA = opened.table("groups").orElseThrow().table("a").orElseThrow();
		groupA.consume("x");
		assertEquals(List.of(DocPath.of("groups", "a", "unknown"), DocPath.of("other")), opened.unknownKeys());
	}

	@Test
	void editAndValidationExceptionsSharePathAwareBase() {
		CstException validation = assertThrows(CstException.class, () -> {
			ValueReader reader = ValueReader.of(doc("x = 1\n").tree());
			reader.requireString("x");
		});
		assertEquals(DocPath.of("x"), validation.path());

		CstException edit = assertThrows(CstException.class,
				() -> doc("").set(DocPath.of("missing"), Value.integer(1)));
		assertEquals(DocPath.of("missing"), edit.path());
	}

	@Test
	void builderRejectsDuplicateFieldsButAllowsTableDefaultsWithRefinements() {
		DocSchema.Builder duplicate = DocSchema.builder().field(DocPath.of("x"), Value.integer(1));
		assertThrows(IllegalArgumentException.class, () -> duplicate.field(DocPath.of("x"), Value.integer(2)));

		DocSchema refined = DocSchema.builder()
				.field(DocPath.of("t"), Value.obj().put("a", Value.integer(1)))
				.field(DocPath.of("t", "b"), Value.integer(2))
				.build();
		Value.Obj tree = refined.defaultTree().getObject("t").orElseThrow();
		assertEquals(Value.integer(1), tree.get("a"));
		assertEquals(Value.integer(2), tree.get("b"));
	}

	@Test
	void builderRejectsCyclicAndOverlyDeepDefaults() {
		Value.Obj cyclicTable = Value.obj();
		cyclicTable.put("self", cyclicTable);
		assertThrows(IllegalArgumentException.class, () -> DocSchema.builder().field(DocPath.of("a"), cyclicTable));

		Value.Arr cyclicArray = Value.arr();
		cyclicArray.add(cyclicArray);
		assertThrows(IllegalArgumentException.class, () -> DocSchema.builder().field(DocPath.of("a"), cyclicArray));

		Value.Obj deep = Value.obj();
		Value.Obj current = deep;
		for (int i = 0; i < TomlParser.MAX_DEPTH + 5; i++) {
			Value.Obj next = Value.obj();
			current.put("n", next);
			current = next;
		}
		assertThrows(IllegalArgumentException.class, () -> DocSchema.builder().field(DocPath.of("deep"), deep));

		// Shared but acyclic values are valid and copied independently.
		Value.Obj shared = Value.obj().put("x", Value.integer(1));
		Value.Obj dag = Value.obj().put("a", shared).put("b", shared);
		Value.Obj defaults = DocSchema.builder().field(DocPath.of("dag"), dag).build().defaultTree();
		assertEquals(Value.integer(1), defaults.getObject("dag").orElseThrow().getObject("a").orElseThrow().get("x"));
		assertEquals(Value.integer(1), defaults.getObject("dag").orElseThrow().getObject("b").orElseThrow().get("x"));
		// Failed field declaration must not pollute the builder with orphan intermediate nodes.
		DocSchema.Builder isolated = DocSchema.builder();
		assertThrows(IllegalArgumentException.class, () -> isolated.field(DocPath.of("bad", "nested"), cyclicTable));
		assertDoesNotThrow(() -> isolated.dynamicTable(DocPath.of("bad")).build());

		// Combined path depth + value depth must not exceed MAX_DEPTH; exact MAX_DEPTH is valid.
		Value.Obj depth254 = Value.obj();
		Value.Obj cur = depth254;
		for (int i = 0; i < TomlParser.MAX_DEPTH - 2; i++) {
			Value.Obj next = Value.obj();
			cur.put("n", next);
			cur = next;
		}
		assertDoesNotThrow(() -> DocSchema.builder().field(DocPath.of("a", "b"), depth254).build().canonical(TomlEdit::canonical));
		assertThrows(IllegalArgumentException.class,
				() -> DocSchema.builder().field(DocPath.of("a", "b", "c"), depth254));
	}

	@Test
	void applyRejectsCyclicModelWithoutTouchingDocument() {
		DocSchema schema = DocSchema.builder().field(DocPath.of("x"), Value.integer(1)).build();
		Document doc = doc("x = 1\n");
		byte[] before = doc.text();
		Value.Obj cyclic = Value.obj();
		cyclic.put("self", cyclic);

		CstException err = assertThrows(EditException.class, () -> schema.apply(doc, cyclic, ReconcilePolicy.SYNC));
		assertNotNull(err.getMessage());
		assertArrayEquals(before, doc.text());
	}

	@Test
	void applyDoesNotInsertModelOnlyKeysOutsideDynamicSections() {
		DocSchema schema = DocSchema.builder().field(DocPath.of("a", "x"), Value.integer(0)).build();
		Document doc = doc("[a]\nx = 1\n");
		Value.Obj model = Value.obj().put("a", Value.obj()
				.put("x", Value.integer(2))
				.put("model-only", Value.integer(3)));

		schema.apply(doc, model, ReconcilePolicy.SYNC);
		String out = text(doc);
		assertTrue(out.contains("x = 2"), out);
		assertFalse(out.contains("model-only"), out);
	}

	@Test
	void applyDoesNotRetrofitBannerOrStaticSectionComments() {
		DocSchema schema = DocSchema.builder()
				.banner("Banner")
				.comment(DocPath.of("network"), "Network settings")
				.field(DocPath.of("network", "port"), Value.integer(1), "port doc")
				.build();
		String src = "[network]\n# custom\nport = 2\n";
		Document doc = doc(src);

		schema.apply(doc, doc.tree(), ReconcilePolicy.SYNC);
		assertEquals(src, text(doc));

		String canonical = new String(schema.canonical(TomlEdit::canonical), StandardCharsets.UTF_8);
		assertTrue(canonical.startsWith("# Banner\n"), canonical);
		assertTrue(canonical.contains("# Network settings\n[network]\n"), canonical);
		assertTrue(canonical.contains("# port doc\nport = 1"), canonical);
	}

	@Test
	void staticSectionCommentsMaterializeWhenCreatedAndNeverRetrofitWhenExisting() {
		DocSchema schema = DocSchema.builder()
				.comment(DocPath.of("outer"), "outer section doc")
				.field(DocPath.of("outer", "inner"), Value.integer(1), "inner doc")
				.build();

		Document emptyEnsure = doc("");
		schema.ensureDefaults(emptyEnsure);
		assertEquals("# outer section doc\n[outer]\n# inner doc\ninner = 1\n", text(emptyEnsure));

		Document emptyApply = doc("");
		schema.apply(emptyApply, Value.obj(), ReconcilePolicy.SYNC);
		assertEquals("# outer section doc\n[outer]\n# inner doc\ninner = 1\n", text(emptyApply));

		// Intermediate section comment in a deeper hierarchy is also materialized when absent.
		DocSchema deep = DocSchema.builder()
				.comment(DocPath.of("a"), "a doc")
				.comment(DocPath.of("a", "b"), "b doc")
				.field(DocPath.of("a", "b", "c"), Value.integer(1), "c doc")
				.build();

		Document deepEmpty = doc("");
		deep.ensureDefaults(deepEmpty);
		assertEquals("# a doc\n[a]\n\n# b doc\n[a.b]\n# c doc\nc = 1\n", text(deepEmpty));

		// When [a] already exists, only the newly created [a.b] gets its section comment.
		Document partial = doc("[a]\nkeep = true\n");
		deep.apply(partial, partial.tree(), ReconcilePolicy.SYNC);
		String partialOut = text(partial);
		assertFalse(partialOut.contains("# a doc"), partialOut);
		assertTrue(partialOut.contains("# b doc\n[a.b]\n# c doc\nc = 1\n"), partialOut);

		// Sub-schema root comment is emitted when materializing a missing prefix, not retrofitted on existing.
		DocSchema sub = DocSchema.builder()
				.comment(DocPath.root(), "sub header")
				.field(DocPath.of("x"), Value.integer(7), "x doc")
				.build();
		Document missingPrefix = doc("");
		sub.ensureDefaults(missingPrefix, DocPath.of("groups", "alpha"));
		assertEquals("# sub header\n[groups.alpha]\n# x doc\nx = 7\n", text(missingPrefix));

		Document existingPrefix = doc("[groups.alpha]\nkeep = 1\n");
		sub.ensureDefaults(existingPrefix, DocPath.of("groups", "alpha"));
		String existingOut = text(existingPrefix);
		assertFalse(existingOut.contains("# sub header"), existingOut);
		assertTrue(existingOut.contains("# x doc\nx = 7\n"), existingOut);
	}

	@Test
	void commentOverridesLastWinsEvenAfterFieldDeclaration() {
		DocSchema afterField = DocSchema.builder()
				.field(DocPath.of("port"), Value.integer(25565), "first")
				.comment(DocPath.of("port"), "second")
				.build();
		assertEquals("# second\nport = 25565\n", new String(afterField.canonical(TomlEdit::canonical), StandardCharsets.UTF_8));

		DocSchema beforeField = DocSchema.builder()
				.comment(DocPath.of("port"), "kept")
				.field(DocPath.of("port"), Value.integer(25565))
				.build();
		assertEquals("# kept\nport = 25565\n", new String(beforeField.canonical(TomlEdit::canonical), StandardCharsets.UTF_8));
	}

	@Test
	void dynamicEntryMergesModelMembersAndMissingSchemaDefaultsInSameSubtable() {
		DocSchema entry = DocSchema.builder()
				.comment(DocPath.root(), "group header")
				.comment(DocPath.of("meta"), "meta header")
				.field(DocPath.of("meta", "deep", "x"), Value.integer(1), "x doc")
				.field(DocPath.of("meta", "deep", "y"), Value.integer(2), "y doc")
				.build();
		DocSchema schema = DocSchema.builder()
				.comment(DocPath.of("groups"), "groups header")
				.dynamicTable(DocPath.of("groups"), entry)
				.build();

		Document doc = doc("");
		Value.Obj model = Value.obj().put("groups", Value.obj().put("a", Value.obj()
				.put("meta", Value.obj().put("deep", Value.obj().put("x", Value.integer(99))))));

		schema.apply(doc, model, ReconcilePolicy.SYNC);
		String out = text(doc);
		assertTrue(out.contains("# groups header\n[groups]"), out);
		assertTrue(out.contains("# group header\n[groups.a]"), out);
		assertTrue(out.contains("# meta header\n[groups.a.meta]"), out);
		assertTrue(out.contains("[groups.a.meta.deep]\n# x doc\nx = 99\n# y doc\ny = 2\n"), out);

		// Idempotence: second apply changes zero bytes.
		byte[] once = doc.text();
		schema.apply(doc, model, ReconcilePolicy.SYNC);
		assertArrayEquals(once, doc.text());
	}

	@Test
	void readerRequireTableAccessorsLongListDefaultAndInvertedBoundsWork() {
		String src = """
				[net]
				port = 8080

				[[servers]]
				host = "a"

				[groups.main]
				enabled = true
				""";
		ValueReader r = TomlEdit.parse(src).document().reader();
		assertEquals(8080, r.requireTable("net").requireInt("port"));
		assertEquals("a", r.requireTableList("servers").get(0).requireString("host"));
		assertTrue(r.requireTableMap("groups").get("main").requireBool("enabled"));
		assertEquals(List.of(10L, 20L), r.longList("missing-nums", List.of(10L, 20L)));
		assertTrue(r.unknownKeys().isEmpty());

		assertEquals(DocPath.of("absent"), assertThrows(ValidationException.class, () -> r.requireTable("absent")).path());
		assertEquals(DocPath.of("absent"), assertThrows(ValidationException.class, () -> r.requireTableList("absent")).path());
		assertEquals(DocPath.of("absent"), assertThrows(ValidationException.class, () -> r.requireTableMap("absent")).path());

		assertThrows(IllegalArgumentException.class, () -> r.intVal("x", 0, 10, 5));
		assertThrows(IllegalArgumentException.class, () -> r.longVal("x", 0L, 10L, 5L));
		assertThrows(IllegalArgumentException.class, () -> r.doubleVal("x", 0.0, 2.0, 1.0));
		assertThrows(IllegalArgumentException.class, () -> r.requireDouble("x", Double.NaN, 1.0));
	}

	@Test
	void applyReplacesScalarAtStaticSectionOrDynamicTableWithoutLeakingModelOnlyKeys() {
		DocSchema entry = DocSchema.builder()
				.comment(DocPath.root(), "entry header")
				.field(DocPath.of("enabled"), Value.bool(true), "enabled doc")
				.build();
		DocSchema schema = DocSchema.builder()
				.comment(DocPath.of("outer"), "outer doc")
				.field(DocPath.of("outer", "x"), Value.integer(0), "x doc")
				.comment(DocPath.of("groups"), "groups doc")
				.dynamicTable(DocPath.of("groups"), entry)
				.build();

		Document doc = doc("outer = 42\ngroups = 99\n");
		Value.Obj model = Value.obj()
				.put("outer", Value.obj()
						.put("x", Value.integer(7))
						.put("model-only", Value.integer(9)))
				.put("groups", Value.obj()
						.put("main", Value.obj().put("enabled", Value.bool(false))));

		schema.apply(doc, model, ReconcilePolicy.SYNC);
		String out = doc.textString();
		assertTrue(out.contains("# outer doc\n[outer]\n# x doc\nx = 7\n"), out);
		assertFalse(out.contains("model-only"), out);
		assertTrue(out.contains("# groups doc\n[groups]\n"), out);
		assertTrue(out.contains("# entry header\n[groups.main]\n# enabled doc\nenabled = false\n"), out);
		assertEquals(new String(schema.canonical(TomlEdit::canonical), StandardCharsets.UTF_8), schema.canonicalString(TomlEdit::canonical));
		assertEquals(new String(schema.canonical(model, TomlEdit::canonical), StandardCharsets.UTF_8), schema.canonicalString(model, TomlEdit::canonical));
	}

	@Test
	void readerIntListEnumListAndRequireListHelpersValidateElementsWithExactPaths() {
		String src = """
				ports = [80, 443]
				overflow = [1, 999999999999]
				modes = ["http", "my-mode"]
				bad-modes = ["http", "nope"]
				tags = ["a", "b"]
				nums = [10, 20]
				""";
		ValueReader r = TomlEdit.parse(src).document().reader();
		assertEquals(List.of(80, 443), r.intList("ports", List.of()));
		assertEquals(List.of(1, 2), r.intList("absent-ints", List.of(1, 2)));
		assertEquals(DocPath.of("overflow", 1), assertThrows(ValidationException.class, () -> r.intList("overflow")).path());

		assertEquals(List.of(Mode.HTTP, Mode.MY_MODE), r.enumList("modes", Mode.class, List.of()));
		assertEquals(List.of(Mode.HTTP), r.enumList("absent-modes", Mode.class, List.of(Mode.HTTP)));
		assertEquals(DocPath.of("bad-modes", 1), assertThrows(ValidationException.class, () -> r.enumList("bad-modes", Mode.class)).path());

		assertEquals(List.of("a", "b"), r.requireStringList("tags"));
		assertEquals(List.of(10L, 20L), r.requireLongList("nums"));
		assertEquals(DocPath.of("missing"), assertThrows(ValidationException.class, () -> r.requireStringList("missing")).path());
		assertEquals(DocPath.of("missing"), assertThrows(ValidationException.class, () -> r.requireLongList("missing")).path());
		assertTrue(r.unknownKeys().isEmpty());
	}

	@Test
	void tableDefaultRefinementsMatchAcrossDefaultTreeCanonicalAndEnsureDefaults() {
		DocSchema schema = DocSchema.builder()
				.field(DocPath.of("t"), Value.obj()
						.put("a", Value.integer(1))
						.put("keep", Value.bool(true))
						.put("sub", Value.obj()
								.put("keep-sub", Value.str("stay"))
								.put("x", Value.integer(1))))
				.field(DocPath.of("t", "a"), Value.integer(2), "refined a")
				.field(DocPath.of("t", "sub", "x"), Value.integer(9), "refined x")
				.build();

		Value.Obj expected = Value.obj().put("t", Value.obj()
				.put("a", Value.integer(2))
				.put("keep", Value.bool(true))
				.put("sub", Value.obj()
						.put("keep-sub", Value.str("stay"))
						.put("x", Value.integer(9))));

		assertEquals(expected, schema.defaultTree());

		String canonical = schema.canonicalString(TomlEdit::canonical);
		assertEquals(expected, TomlEdit.parse(canonical).document().tree());
		assertTrue(canonical.contains("# refined a\na = 2\n"), canonical);
		assertTrue(canonical.contains("# refined x\nx = 9\n"), canonical);

		Document emptyEnsure = TomlDocument.empty();
		schema.ensureDefaults(emptyEnsure);
		assertEquals(expected, emptyEnsure.tree());
		assertEquals("refined a", emptyEnsure.attachedComment(DocPath.of("t", "a")).orElseThrow());
		assertEquals("refined x", emptyEnsure.attachedComment(DocPath.of("t", "sub", "x")).orElseThrow());
	}

	@Test
	void applyReplacesScalarWithModelTableWhenSchemaHasRefinedTableDefault() {
		DocSchema schema = DocSchema.builder()
				.comment(DocPath.of("t"), "t doc")
				.field(DocPath.of("t"), Value.obj().put("a", Value.integer(1)))
				.field(DocPath.of("t", "a"), Value.integer(2), "a doc")
				.field(DocPath.of("t", "b"), Value.integer(3), "b doc")
				.build();

		Document doc = doc("t = 42\n");
		Value.Obj model = Value.obj().put("t", Value.obj().put("a", Value.integer(99)));
		schema.apply(doc, model, ReconcilePolicy.SYNC);

		String out = doc.textString();
		assertTrue(out.contains("# t doc\n[t]\n"), out);
		assertTrue(out.contains("# a doc\na = 99\n"), out);
		assertTrue(out.contains("# b doc\nb = 3\n"), out);
	}

	@Test
	void applyReplacesScalarWithUnmentionedNestedDynamicTableViaReconcile() {
		DocSchema schema = DocSchema.builder()
				.comment(DocPath.of("outer"), "outer doc")
				.dynamicTable(DocPath.of("outer", "groups"))
				.build();

		Document doc = doc("outer = 42\n");
		Value.Obj model = Value.obj().put("outer", Value.obj().put("other", Value.integer(1)));
		schema.apply(doc, model, ReconcilePolicy.SYNC);
		assertEquals(model, doc.tree());
		assertEquals("outer = { other = 1 }\n", doc.textString());
	}

	@Test
	void dynamicEntryReplacesScalarWithTableKeepingBothModelMembersAndEntryDefaults() {
		DocSchema entry = DocSchema.builder()
				.comment(DocPath.of("meta"), "meta doc")
				.field(DocPath.of("meta", "x"), Value.integer(1), "x doc")
				.build();
		DocSchema schema = DocSchema.builder().dynamicTable(DocPath.of("groups"), entry).build();

		Document doc = doc("[groups.a]\nmeta = 42\n");
		Value.Obj model = Value.obj().put("groups", Value.obj()
				.put("a", Value.obj().put("meta", Value.obj().put("y", Value.integer(9)))));

		schema.apply(doc, model, ReconcilePolicy.SYNC);
		String out = doc.textString();
		assertTrue(out.contains("# meta doc\n[groups.a.meta]\n"), out);
		assertTrue(out.contains("y = 9\n"), out);
		assertTrue(out.contains("# x doc\nx = 1\n"), out);

		byte[] once = doc.text();
		schema.apply(doc, model, ReconcilePolicy.SYNC);
		assertArrayEquals(once, doc.text());
	}

	@Test
	void dynamicTableEnforcesMaxDepthBoundaryForNullEntrySchema() {
		List<DocPath.Segment> segs255 = new ArrayList<>();
		for (int i = 0; i < TomlParser.MAX_DEPTH; i++) segs255.add(new DocPath.Segment.Key("k"));
		DocPath path255 = new DocPath(segs255);
		assertThrows(IllegalArgumentException.class, () -> DocSchema.builder().dynamicTable(path255));

		DocPath path254 = path255.parent();
		assertDoesNotThrow(() -> DocSchema.builder().dynamicTable(path254).build());
	}

	@Test
	void readerRequireCollectionsAndMixedCaseEnumMatchingWork() {
		String src = """
				tags = ["a", "b", "a"]
				ports = [80, 443]
				modes = ["http", "my-mode"]
				mixed = "camel-case"
				""";
		ValueReader r = TomlEdit.parse(src).document().reader();

		assertEquals(Set.of("a", "b"), r.requireStringSet("tags"));
		assertEquals(List.of(80, 443), r.requireIntList("ports"));
		assertEquals(List.of(Mode.HTTP, Mode.MY_MODE), r.requireEnumList("modes", Mode.class));
		assertEquals(MixedMode.Camel_Case, r.requireEnum("mixed", MixedMode.class));
		assertTrue(r.unknownKeys().isEmpty());

		assertEquals(DocPath.of("missing-set"),
				assertThrows(ValidationException.class, () -> r.requireStringSet("missing-set")).path());
		assertEquals(DocPath.of("missing-ints"),
				assertThrows(ValidationException.class, () -> r.requireIntList("missing-ints")).path());
		assertEquals(DocPath.of("missing-enums"),
				assertThrows(ValidationException.class, () -> r.requireEnumList("missing-enums", Mode.class)).path());
	}
}
