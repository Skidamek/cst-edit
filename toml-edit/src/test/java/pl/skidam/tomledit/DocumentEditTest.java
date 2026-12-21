package pl.skidam.tomledit;

import pl.skidam.cstedit.*;
import pl.skidam.cstedit.internal.ParseFailure;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

class DocumentEditTest {

	private static void assertFidelity(Document doc) {
		byte[] bytes = doc.bytes();
		ParseResult<TomlDocument> reparsed = TomlEdit.parse(bytes);
		assertTrue(reparsed.isOk(), () -> "INV-6 violated: edited doc failed to reparse:\n" + new String(bytes, StandardCharsets.UTF_8) + "\nError: " + reparsed.error());
		assertEquals(doc.tree(), reparsed.document().tree(), "INV-6 tree mismatch");
		assertArrayEquals(bytes, reparsed.document().bytes(), "INV-6 byte tiling mismatch");
	}

	@Test
	void setPreservesBomCrlfCommentsAndIndentation() {
		String src = "\uFEFF# user banner\r\n  # keep this comment\r\n  bind-port = 25565 # custom port\r\n  other = true\r\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();

		doc.set(DocPath.of("bind-port"), Value.integer(25566));
		assertFidelity(doc);

		String expected = "\uFEFF# user banner\r\n  # keep this comment\r\n  bind-port = 25566 # custom port\r\n  other = true\r\n";
		assertEquals(expected, doc.text());

		// INV-3 idempotence
		byte[] once = doc.bytes();
		doc.set(DocPath.of("bind-port"), Value.integer(25566));
		assertArrayEquals(once, doc.bytes());
	}

	@Test
	void changedListKeepsCommentsAndLayoutOfKeptItems() {
		String src = """
				[modpack.General.main]
				from-server = [
				  # core mods
				  "mods/*.jar", # keep inline note
				  # dropped rule
				  "old/**",
				  "kubejs/**",
				]
				""";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
		Value.Obj model = doc.tree();
		Value.Obj main = model.getObject("modpack").orElseThrow().getObject("General").orElseThrow().getObject("main").orElseThrow();
		main.put("from-server", Value.arr(
				Value.str("mods/*.jar"),
				Value.str("kubejs/**"),
				Value.str("emotes/*")));

		doc.merge(model);
		assertFidelity(doc);

		String out = doc.text();
		assertTrue(out.contains("# core mods\n  \"mods/*.jar\", # keep inline note\n"), out);
		assertFalse(out.contains("old/**"), out);
		assertFalse(out.contains("# dropped rule"), out);
		assertTrue(out.contains("  \"emotes/*\",\n"), out);
		assertEquals(model, doc.tree());

		// INV-3 idempotence
		byte[] once = doc.bytes();
		doc.merge(model);
		assertArrayEquals(once, doc.bytes());
	}

	@Test
	void commentsWorkOnEntriesSectionsAndArrayElements() {
		String src = """
				# section doc
				[server]
				# port doc
				port = 25565
				tags = [
				  # first tag
				  "alpha",
				]
				""";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
		assertEquals(Optional.of("section doc"), doc.comment(DocPath.of("server")));
		assertEquals(Optional.of("port doc"), doc.comment(DocPath.of("server", "port")));
		assertEquals(Optional.of("first tag"), doc.comment(DocPath.of("server", "tags", 0)));

		doc.setComment(DocPath.of("server", "port"), "updated port doc\nsecond line");
		assertFidelity(doc);
		assertEquals(Optional.of("updated port doc\nsecond line"), doc.comment(DocPath.of("server", "port")));

		// INV-3 idempotence
		byte[] once = doc.bytes();
		doc.setComment(DocPath.of("server", "port"), "updated port doc\nsecond line");
		assertArrayEquals(once, doc.bytes());

		// Remove comment
		doc.setComment(DocPath.of("server", "port"), null);
		assertFidelity(doc);
		assertEquals(Optional.empty(), doc.comment(DocPath.of("server", "port")));
	}

	@Test
	void ensureRenameAndRemoveAreIdempotentAndCarryComments() {
		String src = """
				# keep note
				old-key = "hello" # inline note

				[modpack.General.main]
				selection = "REQUIRED"
				""";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();

		// rename carries value, attached comment, and inline note
		doc.rename(DocPath.of("old-key"), DocPath.of("new-key"));
		assertFidelity(doc);
		String afterRename = doc.text();
		assertFalse(afterRename.contains("old-key"), afterRename);
		assertTrue(afterRename.contains("# keep note\nnew-key = \"hello\" # inline note\n"), afterRename);

		// INV-3 idempotence of rename
		byte[] afterRenameBytes = doc.bytes();
		doc.rename(DocPath.of("old-key"), DocPath.of("new-key"));
		assertArrayEquals(afterRenameBytes, doc.bytes());

		// ensure adds missing nested key with comment, with its section
		doc.ensure(DocPath.of("network", "bind-port"), Value.integer(25565), "server port");
		assertFidelity(doc);
		assertEquals(Optional.of(25565L), doc.tree().getObject("network").orElseThrow().getLong("bind-port"));
		assertEquals(Optional.of("server port"), doc.comment(DocPath.of("network", "bind-port")));

		// INV-3 idempotence of ensure
		byte[] afterEnsure = doc.bytes();
		doc.ensure(DocPath.of("network", "bind-port"), Value.integer(9999), "different");
		assertArrayEquals(afterEnsure, doc.bytes());

		// remove deletes key and is idempotent
		doc.remove(DocPath.of("network", "bind-port"));
		assertFidelity(doc);
		assertFalse(doc.tree().getObject("network").orElseThrow().containsKey("bind-port"));
		byte[] afterRemove = doc.bytes();
		doc.remove(DocPath.of("network", "bind-port"));
		assertArrayEquals(afterRemove, doc.bytes());
	}

	@Test
	void failingOperationsAreStrictlyAtomic() {
		String src = "a = 1\n[sec]\nb = [10, 20]\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
		byte[] before = doc.bytes();

		assertThrows(EditException.class, () -> doc.set(DocPath.of("a", "child"), Value.integer(2)));
		assertThrows(EditException.class, () -> doc.set(DocPath.of("sec", "b", 5), Value.integer(2)));
		assertThrows(NullPointerException.class, () -> doc.set(null, Value.integer(2)));
		assertEquals(Optional.empty(), doc.comment(DocPath.of("missing")));
		assertThrows(EditException.class, () -> doc.insert(DocPath.of("sec", "b", 5), Value.integer(30)));
		assertThrows(EditException.class, () -> doc.remove(DocPath.root()));
		assertThrows(EditException.class, () -> doc.ensure(DocPath.of("a", "nested", "x"), Value.integer(1)));
		assertThrows(EditException.class, () -> doc.rename(DocPath.of("sec"), DocPath.of("sec", "child")));
		assertThrows(EditException.class, () -> doc.rename(DocPath.of("a"), DocPath.of("sec", "b", 99, "x")));

		// INV-5: zero bytes changed
		assertArrayEquals(before, doc.bytes());
		assertFidelity(doc);
	}

	@Test
	void insertSubTableUnderNonLastArrayOfTablesElementBindsToTargetElement() {
		String src = "[[a]]\nx = 1\n\n[[a]]\nx = 2\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();

		doc.ensure(DocPath.of("a", 0, "sub"), Value.obj().put("z", Value.integer(9)));
		assertFidelity(doc);

		Value.Arr a = doc.tree().getArray("a").orElseThrow();
		assertEquals(Optional.of(9L), ((Value.Obj) a.get(0)).getObject("sub").orElseThrow().getLong("z"));
		assertFalse(((Value.Obj) a.get(1)).containsKey("sub"));
	}

	@Test
	void dottedKeysInsideInlineTablesPreventDuplicatesAndAllowNestedInsert() {
		String src = "t = { b.c = 1 }\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();

		doc.ensure(DocPath.of("t", "b"), Value.integer(5));
		assertEquals(src, doc.text());
		assertFidelity(doc);

		doc.ensure(DocPath.of("t", "b", "d"), Value.integer(2));
		assertFidelity(doc);
		Value.Obj b = doc.tree().getObject("t").orElseThrow().getObject("b").orElseThrow();
		assertEquals(Optional.of(1L), b.getLong("c"));
		assertEquals(Optional.of(2L), b.getLong("d"));
	}

	@Test
	void commentsSanitizeControlCharsRejectSurrogatesAndPreserveDanglingComments() {
		String src = "# dangling banner\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();

		doc.ensure(DocPath.of("k"), Value.integer(1), "clean\u0001text\u007f");
		assertFidelity(doc);
		assertEquals(Optional.of("cleantext"), doc.comment(DocPath.of("k")));

		byte[] before = doc.bytes();
		assertThrows(EditException.class, () -> doc.setComment(DocPath.of("k"), "bad\uD800surrogate"));
		assertArrayEquals(before, doc.bytes());

		// Rename cannot move child onto its own ancestor
		Document nested = TomlEdit.parse("[x]\ny = 1\n".getBytes(StandardCharsets.UTF_8)).document();
		assertThrows(EditException.class, () -> nested.rename(DocPath.of("x", "y"), DocPath.of("x")));
	}

	@Test
	void setAndMergeHandleDottedKeysInsideInlineTables() {
		Document doc = TomlEdit.parse("t = { a.b = 1, a.c = 2, z = 9 }\n".getBytes(StandardCharsets.UTF_8)).document();
		doc.set(DocPath.of("t", "a"), Value.integer(5));
		assertFidelity(doc);
		assertEquals("t = { a = 5, z = 9 }\n", doc.text());

		// Idempotence
		byte[] once = doc.bytes();
		doc.set(DocPath.of("t", "a"), Value.integer(5));
		assertArrayEquals(once, doc.bytes());

		// Via merge on multiline inline table
		String multi = "t = {\n  z = 9,\n  a.b = 1,\n  a.c = 2\n}\n";
		Document doc2 = TomlEdit.parse(multi.getBytes(StandardCharsets.UTF_8)).document();
		Value.Obj model = Value.obj().put("t", Value.obj().put("z", Value.integer(9)).put("a", Value.integer(5)));
		doc2.merge(model);
		assertFidelity(doc2);
		assertEquals(Optional.of(5L), doc2.tree().getObject("t").orElseThrow().getLong("a"));
		assertEquals(Optional.of(9L), doc2.tree().getObject("t").orElseThrow().getLong("z"));
	}

	@Test
	void insertSubTableUnderDottedTableInsideNonLastArrayOfTablesBindsToTargetElement() {
		String src = "[[a]]\nb.c = 1\n\n[[a]]\nx = 2\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();

		doc.ensure(DocPath.of("a", 0, "b", "sub"), Value.obj().put("z", Value.integer(9)));
		assertFidelity(doc);

		Value.Arr a = doc.tree().getArray("a").orElseThrow();
		Value.Obj elem0 = (Value.Obj) a.get(0);
		Value.Obj elem1 = (Value.Obj) a.get(1);
		assertEquals(Optional.of(1L), elem0.getObject("b").orElseThrow().getLong("c"));
		assertEquals(Optional.of(9L), elem0.getObject("b").orElseThrow().getObject("sub").orElseThrow().getLong("z"));
		assertFalse(elem1.containsKey("b"));
	}

	@Test
	void arrayOfTablesKeepsCommentsAcrossInsertRemoveAndMerge() {
		String src = "# server list\n[[servers]]\n# keep alpha\nhost = \"a\"\nport = 80\n\n[[servers]]\n# keep beta\nhost = \"b\"\nport = 443\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();

		// comment and setComment work on [[servers]] path directly
		assertEquals(Optional.of("server list"), doc.comment(DocPath.of("servers")));
		doc.setComment(DocPath.of("servers"), "updated servers");
		assertFidelity(doc);
		assertEquals(Optional.of("updated servers"), doc.comment(DocPath.of("servers")));

		// insert preserves existing elements' comments
		doc.insert(DocPath.of("servers", 1), Value.obj().put("host", Value.str("mid")).put("port", Value.integer(8080)));
		assertFidelity(doc);
		String afterInsert = doc.text();
		assertTrue(afterInsert.contains("# keep alpha"), afterInsert);
		assertTrue(afterInsert.contains("# keep beta"), afterInsert);
		assertEquals(3, doc.tree().getArray("servers").orElseThrow().size());
		assertEquals(Optional.of("mid"), ((Value.Obj) doc.tree().getArray("servers").orElseThrow().get(1)).getString("host"));

		// remove removes only targeted element
		doc.remove(DocPath.of("servers", 1));
		assertFidelity(doc);
		assertEquals(2, doc.tree().getArray("servers").orElseThrow().size());
		assertTrue(doc.text().contains("# keep beta"));

		// merge appends missing element without touching existing elements
		Value.Obj insertModel = Value.obj().put("servers", Value.arr(
				Value.obj().put("host", Value.str("a")).put("port", Value.integer(80)),
				Value.obj().put("host", Value.str("b")).put("port", Value.integer(443)),
				Value.obj().put("host", Value.str("c")).put("port", Value.integer(9000))));
		doc.merge(insertModel);
		assertFidelity(doc);
		assertEquals(3, doc.tree().getArray("servers").orElseThrow().size());
		String afterAppend = doc.text();
		assertTrue(afterAppend.contains("# keep alpha"), afterAppend);
		assertTrue(afterAppend.contains("# keep beta"), afterAppend);
		byte[] onceInsert = doc.bytes();
		doc.merge(insertModel);
		assertArrayEquals(onceInsert, doc.bytes());

		// merge edits element 0 in place, drops element 2, and preserves comments on kept elements
		Value.Obj syncModel = Value.obj().put("servers", Value.arr(
				Value.obj().put("host", Value.str("a")).put("port", Value.integer(8081)),
				Value.obj().put("host", Value.str("b")).put("port", Value.integer(443))));
		doc.merge(syncModel);
		assertFidelity(doc);
		String afterSync = doc.text();
		assertTrue(afterSync.contains("# updated servers"), afterSync);
		assertTrue(afterSync.contains("# keep alpha"), afterSync);
		assertTrue(afterSync.contains("# keep beta"), afterSync);
		assertEquals(syncModel, doc.tree());
		byte[] onceSync = doc.bytes();
		doc.merge(syncModel);
		assertArrayEquals(onceSync, doc.bytes());

		// Removing down to empty converts cleanly to servers = [] preserving header comment
		doc.remove(DocPath.of("servers", 1));
		doc.remove(DocPath.of("servers", 0));
		assertFidelity(doc);
		assertTrue(doc.tree().getArray("servers").orElseThrow().isEmpty());
		assertEquals(Optional.of("updated servers"), doc.comment(DocPath.of("servers")));
	}

	@Test
	void inlineTableInsertPreservesToml100SingleLineAndMultiline110Comments() {
		// Single-line inline table stays TOML 1.0.0 single-line even when a comment is supplied
		Document doc = TomlEdit.parse("t = { a = 1 }\n".getBytes(StandardCharsets.UTF_8)).document();
		doc.ensure(DocPath.of("t", "b"), Value.integer(2), "omitted for 1.0.0 compat");
		assertFidelity(doc);
		assertEquals("t = { a = 1, b = 2 }\n", doc.text());
		assertEquals(Optional.empty(), doc.comment(DocPath.of("t", "b")));

		// Already-multiline TOML 1.1.0 inline table preserves multiline layout and attaches comment
		Document doc2 = TomlEdit.parse("t = {\n  a = 1,\n}\n".getBytes(StandardCharsets.UTF_8)).document();
		doc2.ensure(DocPath.of("t", "b"), Value.integer(2), "comment for b");
		assertFidelity(doc2);
		assertEquals(Optional.of("comment for b"), doc2.comment(DocPath.of("t", "b")));
		assertEquals(Optional.of(2L), doc2.tree().getObject("t").orElseThrow().getLong("b"));
	}

	@Test
	void removingWhatWasAddedRestoresTheText() {
		for (String src : List.of("a = 1\n", "a = 1", "a = 1\n\n", "[x]\na = 1\n", "[x]\r\na = 1\r\n\r\n", "# only a comment\n", "\n[x]\na = 1\n", "")) {
			for (DocPath added : List.of(DocPath.of("video", "vsync"), DocPath.of("vsync"))) {
				Document doc = TomlEdit.parse(src).document();
				doc.ensure(added, Value.bool(true));
				doc.remove(DocPath.of(((DocPath.Segment.Key) added.segments().get(0)).name()));
				assertEquals(src, doc.text());
			}
		}
	}

	@Test
	void renamePreservesKeyOrderVerticalArraysAndInnerTableComments() {
		// Same-parent vertical array rename preserves position, literal quotes, and element comments
		String arrSrc = "old = [\n  # keep me\n  'mods/*.jar', # inline\n]\nsecond = 2\n";
		Document doc = TomlEdit.parse(arrSrc.getBytes(StandardCharsets.UTF_8)).document();
		doc.rename(DocPath.of("old"), DocPath.of("renamed"));
		assertFidelity(doc);
		assertEquals("renamed = [\n  # keep me\n  'mods/*.jar', # inline\n]\nsecond = 2\n",
				doc.text());

		// Cross-section array move carries vertical array formatting and element comments
		String moveSrc = "[a]\nold = [\n  # keep me\n  'mods/*.jar',\n]\n\n[b]\nx = 1\n";
		Document docMove = TomlEdit.parse(moveSrc.getBytes(StandardCharsets.UTF_8)).document();
		docMove.rename(DocPath.of("a", "old"), DocPath.of("b", "moved"));
		assertFidelity(docMove);
		String movedOut = docMove.text();
		assertTrue(movedOut.contains("# keep me\n  'mods/*.jar',\n]"), movedOut);
		assertFalse(docMove.tree().getObject("a").orElseThrow().containsKey("old"));
		assertEquals(Value.arr(Value.str("mods/*.jar")),
				docMove.tree().getObject("b").orElseThrow().getArray("moved").orElseThrow());

		// Table & sub-table rename preserves all inner comments, inline notes, and formatting
		String tblSrc = "# header doc\n[old]\n# precious comment\nport = 0x63dd # hex port\n\n[old.sub]\n# sub comment\nflag = true\n";
		Document docTbl = TomlEdit.parse(tblSrc.getBytes(StandardCharsets.UTF_8)).document();
		docTbl.rename(DocPath.of("old"), DocPath.of("renamed"));
		assertFidelity(docTbl);
		String tblOut = docTbl.text();
		assertEquals("# header doc\n[renamed]\n# precious comment\nport = 0x63dd # hex port\n\n[renamed.sub]\n# sub comment\nflag = true\n", tblOut);

		// Array-of-tables rename preserves all elements and inner sub-sections
		String aotSrc = "# list doc\n[[old]]\n# item 0\nhost = \"a\"\n\n[old.tls]\nenabled = true\n\n[[old]]\nhost = \"b\"\n";
		Document docAot = TomlEdit.parse(aotSrc.getBytes(StandardCharsets.UTF_8)).document();
		docAot.rename(DocPath.of("old"), DocPath.of("hosts"));
		assertFidelity(docAot);
		String aotOut = docAot.text();
		assertEquals("# list doc\n[[hosts]]\n# item 0\nhost = \"a\"\n\n[hosts.tls]\nenabled = true\n\n[[hosts]]\nhost = \"b\"\n", aotOut);

		// Cross-parent section rename relocates section after dotted-key parent so TOML stays valid
		String relocSrc = "[old]\n# keep\nk = 1\n\n[p]\nx.a = 2\n";
		Document docReloc = TomlEdit.parse(relocSrc.getBytes(StandardCharsets.UTF_8)).document();
		docReloc.rename(DocPath.of("old"), DocPath.of("p", "x", "sub"));
		assertFidelity(docReloc);
		String relocOut = docReloc.text();
		assertTrue(relocOut.contains("# keep\nk = 1"), relocOut);
		assertEquals(Optional.of(1L),
				docReloc.tree().getObject("p").orElseThrow().getObject("x").orElseThrow().getObject("sub").orElseThrow().getLong("k"));
	}

	@Test
	void editsThatWouldExceedMaxNestingDepthFailAtomicallyWithApiException() {
		String deep255 = "[".repeat(255) + "]".repeat(255);
		String src = "a = " + deep255 + "\nt = { x = 1 }\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
		byte[] before = doc.bytes();

		// Moving a 255-deep array into an inline table would reach depth 256 -> must throw EditException atomically
		assertThrows(EditException.class, () -> doc.rename(DocPath.of("a"), DocPath.of("t", "moved")));
		assertArrayEquals(before, doc.bytes());
		assertFidelity(doc);

		// Inserting a 255-deep array into an existing array (depth 256) -> atomic EditException
		Value.Arr arr255 = Value.arr();
		Value.Arr cur = arr255;
		for (int i = 1; i < 255; i++) {
			Value.Arr next = Value.arr();
			cur.add(next);
			cur = next;
		}
		Document listDoc = TomlEdit.parse("list = []\n".getBytes(StandardCharsets.UTF_8)).document();
		byte[] listBefore = listDoc.bytes();
		assertThrows(EditException.class, () -> listDoc.insert(DocPath.of("list", 0), arr255));
		assertArrayEquals(listBefore, listDoc.bytes());
		assertFidelity(listDoc);

		// Setting a 256-deep array directly -> atomic EditException (not leaked ParseFailure)
		Value.Arr arr256 = Value.arr(arr255);
		assertThrows(EditException.class, () -> listDoc.set(DocPath.of("list"), arr256));
		assertArrayEquals(listBefore, listDoc.bytes());

		// Cyclic tables and arrays fail fast with EditException before mutating document
		Value.Obj cyclicTable = Value.obj();
		cyclicTable.put("loop", cyclicTable);
		Document secDoc = TomlEdit.parse("[sec]\nx = 1\n".getBytes(StandardCharsets.UTF_8)).document();
		byte[] secBefore = secDoc.bytes();
		assertThrows(EditException.class, () -> secDoc.ensure(DocPath.of("bad"), cyclicTable));
		assertThrows(EditException.class, () -> secDoc.set(DocPath.of("sec"), cyclicTable));
		assertThrows(EditException.class, () -> secDoc.merge(cyclicTable));
		assertArrayEquals(secBefore, secDoc.bytes());
		assertFidelity(secDoc);
	}

	@Test
	void arrayOfTablesItemsWithOtherKeysAreReplaced() {
		String src = "[[arr]]\na.b.c = 3\na.b.d = 4\n\n[[arr]]\nk = 1\n";
		Document doc = TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
		Value.Obj item = Value.obj().put("k", Value.str("updated"));
		Value.Obj model = Value.obj().put("arr", Value.arr(item, item));

		doc.merge(model);
		assertFidelity(doc);
		assertEquals(model, doc.tree());

		byte[] once = doc.bytes();
		doc.merge(model);
		assertArrayEquals(once, doc.bytes());
	}

	@Test
	void renameDottedTableIntoImplicitSuperTableAddsSectionHeader() {
		// Under an explicit [tbl] + implicit super-table [tbl.a.rn_1.few.dots]
		String src1 = "top.key = 1\n\n[tbl]\na.b.c = 42.666\n\n[tbl.a.rn_1.few.dots]\npolka.dot = \"again?\"\n";
		Document doc1 = TomlEdit.parse(src1.getBytes(StandardCharsets.UTF_8)).document();
		doc1.rename(DocPath.of("top"), DocPath.of("tbl", "a", "rn_1", "few", "rn_0"));
		assertFidelity(doc1);
		assertEquals(Optional.of(1L), doc1.tree()
				.getObject("tbl").orElseThrow()
				.getObject("a").orElseThrow()
				.getObject("rn_1").orElseThrow()
				.getObject("few").orElseThrow()
				.getObject("rn_0").orElseThrow()
				.getLong("key"));

		// Under an [[array-of-tables]] element's implicit super-table (previously threw ClassCastException in Cst.toTable)
		String src2 = "top.key = 1\n\n[[arr]]\nx = 1\n\n[arr.sub.deep]\ny = 2\n";
		Document doc2 = TomlEdit.parse(src2.getBytes(StandardCharsets.UTF_8)).document();
		doc2.rename(DocPath.of("top"), DocPath.of("arr", 0, "sub", "rn_0"));
		assertFidelity(doc2);
		Value.Obj arr0 = (Value.Obj) doc2.tree().getArray("arr").orElseThrow().get(0);
		assertEquals(Optional.of(1L), arr0.getObject("sub").orElseThrow().getObject("rn_0").orElseThrow().getLong("key"));
		assertEquals(Optional.of(2L), arr0.getObject("sub").orElseThrow().getObject("deep").orElseThrow().getLong("y"));
	}

	@Test
	void ensureAddsMissingAncestorsWithoutEmptyIntermediateSections() {
		Document scalar = TomlEdit.parse(new byte[0]).document();
		scalar.ensure(DocPath.of("groups", "a", "selection"), Value.integer(1), "note");
		assertEquals("[groups.a]\n# note\nselection = 1\n", scalar.text());
		assertEquals(Optional.of(1L), scalar.tree()
				.getObject("groups").orElseThrow()
				.getObject("a").orElseThrow()
				.getLong("selection"));

		Document table = TomlEdit.parse(new byte[0]).document();
		table.ensure(DocPath.of("groups", "a"), Value.obj().put("selection", Value.str("X")), "group header");
		assertEquals("# group header\n[groups.a]\nselection = \"X\"\n", table.text());

		Document nested = TomlEdit.parse(new byte[0]).document();
		nested.ensure(DocPath.of("groups", "a"), Value.obj().put("sub", Value.obj().put("x", Value.integer(1))), "group header");
		assertEquals("# group header\n[groups.a]\n\n[groups.a.sub]\nx = 1\n", nested.text());

		// A non-table ancestor still fails atomically.
		Document conflict = TomlEdit.parse("a = 1\n".getBytes(StandardCharsets.UTF_8)).document();
		byte[] before = conflict.bytes();
		assertThrows(EditException.class, () -> conflict.ensure(DocPath.of("a", "b"), Value.integer(2)));
		assertArrayEquals(before, conflict.bytes());
	}

	@Test
	void stringParseEmptyDocumentHasReaderAndAtomicTransactionsWorkCleanly() {
		// TomlEdit.parse(String) succeeds on valid TOML and reports exact position on unpaired surrogates
		Document parsed = TomlEdit.parse("a = 1\n[sec]\nb = 2\n").document();
		assertTrue(parsed.has(DocPath.of("a")));
		assertTrue(parsed.has(DocPath.of("sec", "b")));
		assertFalse(parsed.has(DocPath.of("sec", "missing")));
		assertEquals(1, parsed.reader().requireInt("a"));

		ParseResult<TomlDocument> badSurrogate = TomlEdit.parse("a = 1\nb = \"\uD800\"\n");
		assertFalse(badSurrogate.isOk());
		assertEquals(ErrorKind.INVALID_UTF8, badSurrogate.error().kind());
		assertEquals(2, badSurrogate.error().line());
		assertEquals(6, badSurrogate.error().column());

		// TomlEdit.empty()
		Document empty = TomlEdit.empty();
		assertEquals(0, empty.bytes().length);
		assertTrue(empty.tree().isEmpty());

		// Multi-step atomic transaction commits all steps together and exposes intermediate text()
		Document tx = TomlEdit.parse("old = 1\nkeep = 2\n").document();
		tx.atomic(d -> {
			d.rename(DocPath.of("old"), DocPath.of("renamed"));
			assertTrue(d.text().contains("renamed = 1"));
			d.ensure(DocPath.of("added"), Value.bool(true), "new option");
		});
		assertFidelity(tx);
		assertEquals(Optional.of(1L), tx.tree().getLong("renamed"));
		assertEquals(Optional.of(true), tx.tree().getBoolean("added"));

		// Atomic transaction rolls back ALL earlier steps when a later step fails
		byte[] beforeFail = tx.bytes();
		assertThrows(EditException.class, () -> tx.atomic(d -> {
			d.set(DocPath.of("keep"), Value.integer(999));
			d.ensure(DocPath.of("extra"), Value.integer(5));
			d.set(DocPath.of("keep", "child"), Value.integer(0));
		}));
		assertArrayEquals(beforeFail, tx.bytes());
		assertFidelity(tx);

		// Indexed paths count only key segments toward MAX_DEPTH (exact 255 keys under [[a]] is valid)
		Document aot = TomlEdit.parse("[[a]]\nk = 1\n").document();
		Value.Obj depth253 = Value.obj();
		Value.Obj cur = depth253;
		for (int i = 0; i < TomlParser.MAX_DEPTH - 2; i++) {
			Value.Obj next = Value.obj();
			cur.put("n", next);
			cur = next;
		}
		aot.ensure(DocPath.of("a", 0, "sub"), depth253);
		assertFidelity(aot);
	}

	@Test
	void lcsTrimsCommonPrefixAndSuffixOnLargeArraysAndPreservesComments() {
		StringBuilder sb = new StringBuilder("items = [\n");
		Value.Arr modelArr = Value.arr();
		for (int i = 0; i < 1500; i++) {
			if (i == 10) sb.append("  # keep early\n");
			if (i == 1490) sb.append("  # keep late\n");
			sb.append("  \"v").append(i).append("\",\n");
			if (i == 750) modelArr.add(Value.str("inserted-mid"));
			modelArr.add(Value.str("v" + i));
		}
		sb.append("]\n");
		Document doc = TomlEdit.parse(sb.toString()).document();
		doc.merge(Value.obj().put("items", modelArr));
		assertFidelity(doc);
		String out = doc.text();
		assertTrue(out.contains("# keep early\n  \"v10\",\n"));
		assertTrue(out.contains("# keep late\n  \"v1490\",\n"));
		assertTrue(out.contains("  \"inserted-mid\",\n"));
		assertEquals(1501, doc.tree().getArray("items").orElseThrow().size());
	}

	@Test
	void arrayBoundsThrowWithPathErrorRollsBackAtomicAndSurrogateOffsetHandlesCrAndSupplementaryChars() {
		Document doc = TomlEdit.parse("arr = [1, 2]\nkeep = true\n").document();
		EditException insErr = assertThrows(EditException.class,
				() -> doc.insert(DocPath.of("arr", 5), Value.integer(3)));
		assertEquals(DocPath.of("arr"), insErr.path());
		assertFalse(doc.remove(DocPath.of("arr", 5)));

		byte[] beforeError = doc.bytes();
		assertThrows(AssertionError.class, () -> doc.atomic(d -> {
			d.set(DocPath.of("keep"), Value.bool(false));
			throw new AssertionError("boom");
		}));
		assertArrayEquals(beforeError, doc.bytes());
		assertFidelity(doc);

		ParseResult<TomlDocument> surrogate = TomlEdit.parse("a = \"\uD83D\uDE80\"\r\nb = 1\rc = \"\uD800\"\n");
		assertFalse(surrogate.isOk());
		assertEquals(ErrorKind.INVALID_UTF8, surrogate.error().kind());
		assertEquals(3, surrogate.error().line());
		assertEquals(6, surrogate.error().column());
		assertEquals(23, surrogate.error().byteOffset());

		ParseResult<TomlDocument> leadingLow = TomlEdit.parse("\uDC00");
		assertFalse(leadingLow.isOk());
		assertEquals(1, leadingLow.error().line());
		assertEquals(1, leadingLow.error().column());
		assertEquals(0, leadingLow.error().byteOffset());
	}

	private static String after(String src, Consumer<Document> edit) {
		Document doc = TomlEdit.parse(src).document();
		edit.accept(doc);
		assertFidelity(doc);
		return doc.text();
	}

	@Test
	void setAddsWhatIsMissing() {
		assertEquals("a = 1\n\n[net.http]\nport = 80\n", after("a = 1\n", d -> d.set(DocPath.of("net", "http", "port"), Value.integer(80))));
		assertEquals("a = 1\nmask = 0xFF\n", after("a = 1\n", d -> d.setSource(DocPath.of("mask"), "0xFF")));
		assertEquals("a = 1\nb = { x = 1_000 }\n", after("a = 1\n", d -> d.setSource(DocPath.of("b"), "{ x = 1_000 }")));
	}

	@Test
	void setChangesOnlyWhatDiffersInListsAndSections() {
		String list = "packs = [\n  # the base\n  'base',\n  'old', # why old\n  'extra', # why extra\n]\n";
		assertEquals("packs = [\n  # the base\n  'base',\n  'new',\n  'extra', # why extra\n]\n",
				after(list, d -> d.set(DocPath.of("packs"), Value.arr(Value.str("base"), Value.str("new"), Value.str("extra")))));

		String section = "[net]\n# the port\nport = 1 # keep\nhost = 'a'\n\n[net.tls]\non = true\n\n[other]\nx = 1\n";
		assertEquals("[net]\n# the port\nport = 2 # keep\nname = \"n\"\n\n[other]\nx = 1\n",
				after(section, d -> d.set(DocPath.of("net"), Value.obj().put("port", Value.integer(2)).put("name", Value.str("n")))));
	}

	@Test
	void setOnTheRootMakesTheWholeDocumentEqual() {
		Value.Obj tree = Value.obj().put("keep", Value.integer(1)).put("s", Value.obj().put("b", Value.integer(3)));
		assertEquals("# k\nkeep = 1\n\n[s]\nb = 3\n",
				after("# k\nkeep = 1\ngone = 2\n\n[s]\na = 1\nb = 2\n", d -> d.set(DocPath.root(), tree)));
	}

	@Test
	void anEmptiedTableStaysEvenWithoutAHeaderOfItsOwn() {
		assertEquals("[a.b]\n", after("[a.b.c]\nx = 1\n", d -> d.set(DocPath.of("a", "b"), Value.obj())));
		assertEquals("t = { a = {} }\n", after("t = { a.b = 1 }\n", d -> d.set(DocPath.of("t", "a"), Value.obj())));
	}

	@Test
	void replacedStringsKeepTheirQuotes() {
		assertEquals("a = 'new'\n", after("a = 'old'\n", d -> d.set(DocPath.of("a"), Value.str("new"))));
		assertEquals("a = \"it's\"\n", after("a = 'old'\n", d -> d.set(DocPath.of("a"), Value.str("it's"))));
		assertEquals("a = \"C:\\\\x\"\n", after("a = \"old\"\n", d -> d.set(DocPath.of("a"), Value.str("C:\\x"))));
		assertEquals("a = \"\"\"\none\n\\\"two\\\"\"\"\"\n", after("a = \"\"\"\nold\n\"\"\"\n", d -> d.set(DocPath.of("a"), Value.str("one\n\"two\""))));
		assertEquals("a = '''one\ntwo'''\n", after("a = '''old'''\n", d -> d.set(DocPath.of("a"), Value.str("one\ntwo"))));
		assertEquals("a = ['x', 'y']\n", after("a = ['x']\n", d -> d.append(DocPath.of("a"), Value.str("y"))));
	}

	@Test
	void listsAreEditedByPosition() {
		assertEquals("packs = [\"a\", \"b\"]\n", after("", d -> {
			d.append(DocPath.of("packs"), Value.str("b"));
			d.insert(DocPath.of("packs", 0), Value.str("a"));
		}));
		assertEquals("[[s]]\nx = 1\n", after("", d -> d.append(DocPath.of("s"), Value.obj().put("x", Value.integer(1)))));
		// A block between two others is spaced like they were
		assertEquals("[[s]]\nx = 1\n[[s]]\nx = 9\n[[s]]\nx = 2\n",
				after("[[s]]\nx = 1\n[[s]]\nx = 2\n", d -> d.insert(DocPath.of("s", 1), Value.obj().put("x", Value.integer(9)))));
		assertEquals("[a]\nx = 1\n[a.n]\nz = 1\n[b]\ny = 1\n",
				after("[a]\nx = 1\n[b]\ny = 1\n[c]\nz = 1\n", d -> d.rename(DocPath.of("c"), DocPath.of("a", "n"))));
		String vertical = "packs = [\n  'a', # first\n  'b' # last\n]\n";
		assertEquals(vertical, after(vertical, d -> {
			d.append(DocPath.of("packs"), Value.str("c"));
			d.remove(DocPath.of("packs", 2));
		}));
		Document doc = TomlEdit.parse("packs = ['a', 'b']\n").document();
		assertTrue(doc.remove(DocPath.of("packs", 0)));
		assertFalse(doc.remove(DocPath.of("packs", 1)));
		assertEquals("packs = ['b']\n", doc.text());
		assertEquals(Value.str("b"), doc.get(DocPath.of("packs", 0)));
		assertNull(doc.get(DocPath.of("packs", 1)));
		assertThrows(EditException.class, () -> doc.insert(DocPath.of("missing", 1), Value.str("x")));
		assertThrows(EditException.class, () -> doc.insert(DocPath.of("packs"), Value.str("x")));
	}
}
