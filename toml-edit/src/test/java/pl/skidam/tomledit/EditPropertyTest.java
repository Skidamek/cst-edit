package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Property tests verifying INV-1 through INV-6 over randomized TOML documents and random
 * operation sequences (including CRLF, BOM, vertical/inline arrays, inline tables, dotted keys,
 * and nested sections).
 */
class EditPropertyTest {

	@Test
	void randomOperationSequencesPreserveInvariantsAndIdempotence() {
		String[] seeds = {
				// 1. AutoModpack-like CRLF with BOM and vertical arrays
				"\uFEFF# banner\r\nmodpack-host = true # keep\r\nbind-port = 25565\r\n\r\n[modpack]\r\nname = \"Pack\"\r\n\r\n[modpack.General.main]\r\n# doc\r\nfrom-server = [\r\n  # mods\r\n  \"mods/*.jar\", # inline\r\n  \"kubejs/**\",\r\n]\r\n",
				// 2. Dotted keys, inline tables (including dotted keys inside inline tables), mixed arrays
				"a.b = 1\na.c = 2\ninline = { x = 10, y.z = 20 }\nlist = [1, 2, 3]\nempty = []\n",
				// 3. Array of tables (with dotted keys & sub-sections) and empty sections
				"title = \"demo\"\n\n# servers\n[[servers]]\nhost = \"a\"\nport = 80\ndot.k = 1\n\n[[servers]]\nhost = \"b\"\nport = 443\n\n[empty]\n",
				// 4. Empty document
				"",
				// 5. Comment-only document without trailing newline
				"# just a comment"
		};

		Random rng = new Random(0xE017_5001L);
		for (int s = 0; s < seeds.length; s++) {
			for (int trial = 0; trial < 20; trial++) {
				int seedIdx = s;
				int trialIdx = trial;
				TomlDocument doc = TomlEdit.parse(seeds[s].getBytes(StandardCharsets.UTF_8)).document();
				for (int step = 0; step < 12; step++) {
					int stepIdx = step;
					applyRandomOp(doc, rng, seedIdx, trialIdx, stepIdx);
					assertInvariants(doc, seedIdx, trialIdx, stepIdx);
				}
			}
		}
	}

	@Test
	void sourceTextRoundTripsAndKeepsItsSpelling() {
		TomlDocument doc = TomlEdit.parse("""
				hex = 0xFF # note
				rate = 1_000.50
				list = [ 'a',
				  "b", # why
				]
				inline = { x = 1, y.z = 'q' }

				[[servers]]
				port = 8_0
				""").document();
		byte[] before = doc.bytes();
		List<DocPath> paths = new ArrayList<>();
		collectPaths(doc.tree(), DocPath.root(), paths, new ArrayList<>(), new ArrayList<>());
		for (DocPath path : paths) doc.setSource(path, doc.source(path));
		assertArrayEquals(before, doc.bytes());

		doc.setSource(DocPath.of("hex"), "0b1010_0000");
		assertTrue(doc.text().startsWith("hex = 0b1010_0000 # note\n"));
		for (String bad : List.of("", "1 2", "[1", "1 # x", "a = 1")) {
			assertThrows(EditException.class, () -> doc.setSource(DocPath.of("rate"), bad), bad);
		}
	}

	@Test
	void removingAnAddedSectionGivesBackTheSameText() {
		String[] gaps = {"", "\n", "\n\n", "# note\n", "\n# note\n", "# note\n\n"};
		Value.Obj flat = Value.obj().put("k", Value.integer(9));
		Value.Obj nested = Value.obj().put("k", Value.integer(9)).put("sub", Value.obj().put("z", Value.integer(1)));
		for (String top : List.of("", "x = 1\n", "x = 1\n\n")) {
			for (String first : gaps) {
				for (String second : gaps) {
					for (String end : gaps) {
						String text = top + "[[a]]\nk = 1\n" + first + "[[a]]\nk = 2\n" + second + "[b]\nk = 3\n" + end;
						for (Value.Obj added : List.of(flat, nested)) {
							for (int at = 0; at <= 2; at++) assertAddingAndRemovingKeeps(text, DocPath.of("a", at), added);
							assertAddingAndRemovingKeeps(text, DocPath.of("c"), added);
							assertAddingAndRemovingKeeps(text, DocPath.of("b", "c"), added);
						}
					}
				}
			}
		}
	}

	private static void assertAddingAndRemovingKeeps(String text, DocPath path, Value.Obj added) {
		TomlDocument doc = TomlEdit.parse(text).document();
		if (path.last() instanceof DocPath.Segment.Index) doc.insert(path, added);
		else doc.set(path, added);
		String between = doc.text();
		doc.remove(path);
		assertEquals(text, doc.text(), () -> path + " was added as:\n" + between);
	}

	private static void applyRandomOp(TomlDocument doc, Random rng, int s, int t, int step) {
		Value.Obj tree = doc.tree();
		List<DocPath> allPaths = new ArrayList<>();
		List<DocPath> tablePaths = new ArrayList<>();
		List<DocPath> arrayPaths = new ArrayList<>();
		tablePaths.add(DocPath.root());
		collectPaths(tree, DocPath.root(), allPaths, tablePaths, arrayPaths);

		int op = rng.nextInt(9);
		switch (op) {
			case 0 -> { // set existing path + idempotence check
				if (allPaths.isEmpty()) return;
				DocPath target = allPaths.get(rng.nextInt(allPaths.size()));
				Value val = randomScalarOrArray(rng);
				doc.set(target, val);
				byte[] once = doc.bytes();
				doc.set(target, val);
				assertArrayEquals(once, doc.bytes(), () -> "set not idempotent at " + target + " (s=" + s + ",t=" + t + ",step=" + step + ")");
			}
			case 1 -> { // insert (including [[array-of-tables]])
				if (arrayPaths.isEmpty()) return;
				DocPath arrPath = arrayPaths.get(rng.nextInt(arrayPaths.size()));
				Value.Arr arr = (Value.Arr) tree.get(arrPath);
				if (arr == null) return;
				int idx = rng.nextInt(arr.size() + 1);
				Value elem = isArrayOfTables(arr) && rng.nextBoolean()
						? Value.obj().put("host", randomScalar(rng)).put("port", Value.integer(rng.nextInt(1000)))
						: randomScalar(rng);
				doc.insert(arrPath.appended(idx), elem);
			}
			case 2 -> { // remove item (including [[array-of-tables]])
				if (arrayPaths.isEmpty()) return;
				DocPath arrPath = arrayPaths.get(rng.nextInt(arrayPaths.size()));
				Value.Arr arr = (Value.Arr) tree.get(arrPath);
				if (arr == null || arr.isEmpty()) return;
				int idx = rng.nextInt(arr.size());
				doc.remove(arrPath.appended(idx));
			}
			case 3 -> { // ensure + idempotence
				DocPath parent = tablePaths.get(rng.nextInt(tablePaths.size()));
				// Avoid ensuring inside an inline table parent when adding a subtable
				DocPath target = parent.appended("k" + rng.nextInt(6));
				Value val = randomScalarOrArray(rng);
				String comment = rng.nextBoolean() ? "doc for " + target.last() : null;
				doc.ensure(target, val, comment);
				byte[] once = doc.bytes();
				doc.ensure(target, val, comment);
				assertArrayEquals(once, doc.bytes(), () -> "ensure not idempotent at " + target);
			}
			case 4 -> { // rename (same-parent and cross-parent) + idempotence
				List<DocPath> memberPaths = allPaths.stream().filter(p -> p.last() instanceof DocPath.Segment.Key).toList();
				if (memberPaths.isEmpty()) return;
				DocPath from = memberPaths.get(rng.nextInt(memberPaths.size()));
				DocPath toParent = rng.nextBoolean() ? from.parent() : tablePaths.get(rng.nextInt(tablePaths.size()));
				DocPath to = toParent.appended("r" + rng.nextInt(6));
				if (to.startsWith(from) || from.startsWith(to) || from.equals(to)) return;
				doc.rename(from, to);
				byte[] once = doc.bytes();
				doc.rename(from, to);
				assertArrayEquals(once, doc.bytes(), () -> "rename not idempotent " + from + " -> " + to);
			}
			case 5 -> { // remove + idempotence
				List<DocPath> memberPaths = allPaths.stream().filter(p -> p.last() instanceof DocPath.Segment.Key).toList();
				if (memberPaths.isEmpty()) return;
				DocPath target = memberPaths.get(rng.nextInt(memberPaths.size()));
				doc.remove(target);
				byte[] once = doc.bytes();
				doc.remove(target);
				assertArrayEquals(once, doc.bytes(), () -> "remove not idempotent at " + target);
			}
			case 6 -> { // setComment + idempotence (entries, sections, and [[array-of-tables]])
				List<DocPath> memberPaths = allPaths.stream().filter(p -> p.last() instanceof DocPath.Segment.Key).toList();
				if (memberPaths.isEmpty()) return;
				DocPath target = memberPaths.get(rng.nextInt(memberPaths.size()));
				CstNavigator.Target resolved = CstNavigator.resolve(doc.cst(), target);
				if (!(resolved instanceof CstNavigator.EntryTarget
						|| resolved instanceof CstNavigator.SectionTarget
						|| resolved instanceof CstNavigator.ArrayOfTablesTarget)) return;
				String comment = rng.nextBoolean() ? "note " + rng.nextInt(10) : null;
				doc.setComment(target, comment);
				byte[] once = doc.bytes();
				doc.setComment(target, comment);
				assertArrayEquals(once, doc.bytes(), () -> "setComment not idempotent at " + target);
			}
			case 7 -> { // set the whole document + idempotence
				Value.Obj model = mutateTableCopy(doc.tree(), rng);
				doc.set(DocPath.root(), model);
				assertEquals(model, doc.tree());
				byte[] once = doc.bytes();
				doc.set(DocPath.root(), model);
				assertArrayEquals(once, doc.bytes(), "set not idempotent");
			}
			default -> { // merge + idempotence
				Value.Obj model = mutateTableCopy(doc.tree(), rng);
				doc.merge(model);
				byte[] once = doc.bytes();
				doc.merge(model);
				assertArrayEquals(once, doc.bytes(), "merge not idempotent");
			}
		}
	}

	private static void assertInvariants(TomlDocument doc, int s, int t, int step) {
		byte[] bytes = doc.bytes();
		ParseResult<TomlDocument> reparsed = TomlEdit.parse(bytes);
		assertTrue(reparsed.isOk(), () -> "INV-6 reparse failed (s=" + s + ",t=" + t + ",step=" + step + "): "
				+ reparsed.error() + "\n--- DOC ---\n" + new String(bytes, StandardCharsets.UTF_8));
		assertEquals(doc.tree(), reparsed.document().tree(), () -> "INV-6 tree mismatch (s=" + s + ",t=" + t + ",step=" + step + ")");
		assertArrayEquals(bytes, reparsed.document().bytes(), () -> "INV-6 byte mismatch");
	}

	private static void collectPaths(Value.Obj table, DocPath base,
			List<DocPath> all, List<DocPath> tables, List<DocPath> arrays) {
		for (var e : table.members().entrySet()) {
			DocPath p = base.appended(e.getKey());
			all.add(p);
			if (e.getValue() instanceof Value.Obj sub) {
				tables.add(p);
				collectPaths(sub, p, all, tables, arrays);
			} else if (e.getValue() instanceof Value.Arr arr) {
				arrays.add(p);
				for (int i = 0; i < arr.size(); i++) {
					if (arr.get(i) instanceof Value.Obj elemTbl) {
						DocPath ep = p.appended(i);
						tables.add(ep);
						collectPaths(elemTbl, ep, all, tables, arrays);
					}
				}
			}
		}
	}

	private static Value.Obj mutateTableCopy(Value.Obj tbl, Random rng) {
		Value.Obj copy = Value.obj();
		if (rng.nextInt(4) == 0) copy.put("m" + rng.nextInt(4), randomScalarOrArray(rng));
		for (var e : tbl.members().entrySet()) {
			if (rng.nextInt(8) == 0 || copy.containsKey(e.getKey())) continue;
			Value v = e.getValue();
			if (v instanceof Value.Obj sub) {
				copy.put(e.getKey(), mutateTableCopy(sub, rng));
			} else if (v instanceof Value.Arr arr) {
				Value.Arr next = Value.arr();
				boolean aot = isArrayOfTables(arr);
				for (Value item : arr.elements()) {
					if (rng.nextInt(3) != 0) {
						next.add(aot && item instanceof Value.Obj t && rng.nextBoolean() ? mutateTableCopy(t, rng) : item);
					}
				}
				if (rng.nextBoolean()) {
					next.add(aot
							? Value.obj().put("host", randomScalar(rng)).put("port", Value.integer(rng.nextInt(1000)))
							: randomScalar(rng));
				}
				copy.put(e.getKey(), next);
			} else if (rng.nextInt(3) == 0) {
				copy.put(e.getKey(), randomScalar(rng));
			} else {
				copy.put(e.getKey(), v);
			}
		}
		return copy;
	}

	private static boolean isArrayOfTables(Value.Arr arr) {
		if (arr.isEmpty()) return false;
		for (int i = 0; i < arr.size(); i++) {
			if (!(arr.get(i) instanceof Value.Obj)) return false;
		}
		return true;
	}

	private static Value randomScalar(Random rng) {
		return switch (rng.nextInt(4)) {
			case 0 -> Value.str(new String[] {"mods/*.jar", "C:\\tmp\\x", "hello", "val-" + rng.nextInt(5)}[rng.nextInt(4)]);
			case 1 -> Value.integer(rng.nextInt(100) - 20);
			case 2 -> Value.bool(rng.nextBoolean());
			default -> Value.floating(rng.nextInt(20) * 0.5);
		};
	}

	private static Value randomScalarOrArray(Random rng) {
		if (rng.nextInt(4) == 0) {
			Value.Arr arr = Value.arr();
			int n = rng.nextInt(3);
			for (int i = 0; i < n; i++) arr.add(randomScalar(rng));
			return arr;
		}
		return randomScalar(rng);
	}
}
