package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Byte-level mutation and random edit-sequence fuzzer for TOML 1.1.0 parsing, writing,
 * and editing.
 */
public final class FuzzMain {
	private static final Path SUITE_DIR = Path.of("src/test/resources/toml-test");

	private FuzzMain() {}

	public static void main(String[] args) throws IOException {
		long seed = Long.parseLong(System.getProperty("tomledit.seed", "0"));
		int iters = Integer.parseInt(System.getProperty("tomledit.iters", "50000"));
		runFuzz(seed, iters);
		System.out.println("Fuzz passed: " + iters + " iterations (seed=" + seed + ")");
	}

	static void runFuzz(long seed, int iters) throws IOException {
		List<byte[]> corpus = loadCorpus();
		if (corpus.size() < 100) {
			throw new AssertionError("Fuzz corpus too small (" + corpus.size() + "): missing toml-test manifest?");
		}
		Random rng = new Random(seed);
		int parsedOk = 0;
		int editOps = 0;

		for (int i = 0; i < iters; i++) {
			byte[] base = corpus.get(rng.nextInt(corpus.size()));
			byte[] mutated = (i % 5 == 0) ? base : mutate(base, rng);

			ParseResult<TomlDocument> res;
			try {
				res = TomlEdit.parse(mutated);
			} catch (Throwable t) {
				throw new AssertionError("Parser threw uncaught exception at iter " + i + " (seed=" + seed + "): "
						+ preview(mutated), t);
			}

			if (!res.isOk()) {
				ParseError err = res.error();
				if (err.line() < 1 || err.column() < 1 || err.byteOffset() < 0 || err.byteOffset() > mutated.length) {
					throw new AssertionError("Invalid ParseError bounds at iter " + i + ": " + err);
				}
				continue;
			}

			parsedOk++;
			TomlDocument doc = res.document();
			if (!Arrays.equals(mutated, Cst.render(doc.cst()))) {
				throw new AssertionError("Byte-exact CST tiling failed at iter " + i + ": " + preview(mutated));
			}

			// Write round-trip check (INV-4)
			Value.Obj tree = doc.tree();
			byte[] written = TomlEdit.write(tree);
			ParseResult<TomlDocument> writtenParsed = TomlEdit.parse(written);
			if (!writtenParsed.isOk()) {
				throw new AssertionError("Written output failed to parse at iter " + i + ": " + writtenParsed.error()
						+ "\n" + new String(written, StandardCharsets.UTF_8));
			}
			if (!tree.equals(writtenParsed.document().tree())) {
				throw new AssertionError("Write round-trip tree mismatch at iter " + i);
			}

			if (parsedOk % 4 == 0) {
				editOps += runEditBurst(doc, rng, i, seed);
			}
		}
		if (parsedOk == 0 || editOps == 0) {
			throw new AssertionError("Fuzz exercised too few valid documents (parsedOk=" + parsedOk + ", editOps=" + editOps + ")");
		}
	}

	private static int runEditBurst(Document doc, Random rng, int iter, long seed) {
		int ops = 0;
		for (int step = 0; step < 5; step++) {
			byte[] beforeBytes = doc.bytes();
			Value.Obj beforeTree = doc.tree();
			List<DocPath> memberPaths = new ArrayList<>();
			List<DocPath> tablePaths = new ArrayList<>();
			List<DocPath> arrayPaths = new ArrayList<>();
			tablePaths.add(DocPath.root());
			collectPaths(beforeTree, DocPath.root(), memberPaths, tablePaths, arrayPaths);

			int op = rng.nextInt(10);
			Runnable idempotenceCheck = null;
			try {
				switch (op) {
					case 0 -> { // set + INV-2
						if (memberPaths.isEmpty()) continue;
						DocPath p = memberPaths.get(rng.nextInt(memberPaths.size()));
						Value v = rng.nextBoolean() ? mutateValue(beforeTree.get(p), rng) : randomVal(rng);
						doc.set(p, v);
						if (!v.equals(doc.tree().get(p))) {
							throw new AssertionError("INV-2 set value mismatch at " + p);
						}
						idempotenceCheck = () -> doc.set(p, v);
					}
					case 1 -> { // ensure + INV-2
						DocPath parent = tablePaths.get(rng.nextInt(tablePaths.size()));
						DocPath p = parent.appended("fz_" + rng.nextInt(5));
						Value v = randomVal(rng);
						String c = rng.nextBoolean() ? "fuzz note" : null;
						doc.ensure(p, v, c);
						if (doc.tree().get(p) == null) {
							throw new AssertionError("INV-2 ensure did not add " + p);
						}
						idempotenceCheck = () -> doc.ensure(p, v, c);
					}
					case 2 -> { // remove + INV-2
						if (memberPaths.isEmpty()) continue;
						DocPath p = memberPaths.get(rng.nextInt(memberPaths.size()));
						doc.remove(p);
						if (doc.tree().get(p) != null) {
							throw new AssertionError("INV-2 remove left key present at " + p);
						}
						idempotenceCheck = () -> doc.remove(p);
					}
					case 3 -> { // rename (same-parent, root, and nested destinations) + INV-2
						if (memberPaths.isEmpty()) continue;
						DocPath from = memberPaths.get(rng.nextInt(memberPaths.size()));
						DocPath toParent = switch (rng.nextInt(3)) {
							case 0 -> from.parent();
							case 1 -> DocPath.root();
							default -> tablePaths.get(rng.nextInt(tablePaths.size()));
						};
						DocPath to = toParent.appended("rn_" + rng.nextInt(5));
						Value prevFrom = beforeTree.get(from);
						Value prevTo = beforeTree.get(to);
						doc.rename(from, to);
						if (!from.equals(to)) {
							Value.Obj afterTree = doc.tree();
							if (afterTree.get(from) != null) {
								throw new AssertionError("INV-2 rename left source present: " + from + " -> " + to);
							}
							Value expectedTo = prevTo != null ? prevTo : prevFrom;
							if (!expectedTo.equals(afterTree.get(to))) {
								throw new AssertionError("INV-2 rename destination mismatch: " + from + " -> " + to);
							}
						}
						idempotenceCheck = () -> doc.rename(from, to);
					}
					case 4 -> { // set the whole document, or merge into it
						Value.Obj model = mutateModel(beforeTree, rng);
						boolean exact = rng.nextBoolean();
						Runnable edit = exact ? () -> doc.set(DocPath.root(), model) : () -> doc.merge(model);
						edit.run();
						Value.Obj expected = exact ? model : merged(beforeTree, model);
						if (!expected.equals(doc.tree())) {
							throw new AssertionError("INV-2 " + (exact ? "set" : "merge") + " mismatch\nwant " + expected + "\nhave " + doc.tree());
						}
						idempotenceCheck = edit;
					}
					case 5 -> { // setComment + comment
						if (memberPaths.isEmpty()) continue;
						DocPath p = memberPaths.get(rng.nextInt(memberPaths.size()));
						String c = rng.nextBoolean() ? "c" + rng.nextInt(10) : null;
						doc.setComment(p, c);
						doc.comment(p);
						idempotenceCheck = () -> doc.setComment(p, c);
					}
					case 6 -> { // insert (scalars and tables, including [[array-of-tables]]) + INV-2
						if (arrayPaths.isEmpty()) continue;
						DocPath p = arrayPaths.get(rng.nextInt(arrayPaths.size()));
						Value.Arr arr = (Value.Arr) beforeTree.get(p);
						if (arr == null) continue;
						int idx = rng.nextInt(arr.size() + 1);
						Value elem = rng.nextBoolean() ? Value.obj().put("k", randomScalar(rng)) : randomScalar(rng);
						doc.insert(p.appended(idx), elem);
						Value.Arr afterArr = (Value.Arr) doc.tree().get(p);
						if (afterArr == null || afterArr.size() != arr.size() + 1 || !elem.equals(afterArr.get(idx))) {
							throw new AssertionError("INV-2 insert mismatch at " + p + "[" + idx + "]");
						}
					}
					case 7 -> { // remove item + INV-2
						if (arrayPaths.isEmpty()) continue;
						DocPath p = arrayPaths.get(rng.nextInt(arrayPaths.size()));
						Value.Arr arr = (Value.Arr) beforeTree.get(p);
						if (arr == null || arr.isEmpty()) continue;
						int idx = rng.nextInt(arr.size());
						doc.remove(p.appended(idx));
						Value.Arr afterArr = (Value.Arr) doc.tree().get(p);
						if (afterArr == null || afterArr.size() != arr.size() - 1) {
							throw new AssertionError("INV-2 remove size mismatch at " + p);
						}
					}
					case 8 -> { // append, creating the list when missing + INV-2
						DocPath p = rng.nextBoolean() || arrayPaths.isEmpty()
								? tablePaths.get(rng.nextInt(tablePaths.size())).appended("ins_" + rng.nextInt(6))
								: arrayPaths.get(rng.nextInt(arrayPaths.size()));
						Value v = randomVal(rng);
						doc.append(p, v);
						Value.Arr list = (Value.Arr) doc.get(p);
						if (!v.equals(list.get(list.size() - 1))) throw new AssertionError("INV-2 append mismatch at " + p);
					}
					default -> { // setSource, creating the key when missing + INV-2
						DocPath p = tablePaths.get(rng.nextInt(tablePaths.size())).appended("src_" + rng.nextInt(3));
						doc.setSource(p, "0x1_F");
						if (!Value.integer(31).equals(doc.get(p)) || !"0x1_F".equals(doc.source(p))) {
							throw new AssertionError("INV-2 setSource mismatch at " + p);
						}
						idempotenceCheck = () -> doc.setSource(p, "0x1_F");
					}
				}
			} catch (EditException expected) {
				// INV-5: failed edit must leave both bytes and semantic tree untouched
				if (!Arrays.equals(beforeBytes, doc.bytes()) || !beforeTree.equals(doc.tree())) {
					throw new AssertionError("INV-5 atomicity violated at iter " + iter + " (seed=" + seed + ")");
				}
				continue;
			}

			// INV-3: check idempotence outside INV-5 catch so a throw on 2nd call fails clearly
			if (idempotenceCheck != null) {
				byte[] once = doc.bytes();
				idempotenceCheck.run();
				byte[] twice = doc.bytes();
				if (!Arrays.equals(once, twice)) {
					throw new AssertionError("INV-3 op " + op + " not idempotent at iter " + iter + " (seed=" + seed + ")\n"
							+ "--- BEFORE ---\n" + new String(beforeBytes, StandardCharsets.UTF_8) + "\n"
							+ "--- ONCE ---\n" + new String(once, StandardCharsets.UTF_8) + "\n"
							+ "--- TWICE ---\n" + new String(twice, StandardCharsets.UTF_8));
				}
			}

			ops++;
			// INV-6: edited document must reparse cleanly to identical tree
			byte[] after = doc.bytes();
			ParseResult<TomlDocument> reparsed = TomlEdit.parse(after);
			if (!reparsed.isOk()) {
				throw new AssertionError("INV-6 reparse failed at iter " + iter + " (seed=" + seed + "): "
						+ reparsed.error() + "\n" + new String(after, StandardCharsets.UTF_8));
			}
			if (!doc.tree().equals(reparsed.document().tree())) {
				throw new AssertionError("INV-6 tree mismatch at iter " + iter + " (seed=" + seed + ")\n"
						+ "live:     " + doc.tree() + "\n"
						+ "reparsed: " + reparsed.document().tree() + "\n"
						+ "--- DOC ---\n" + new String(after, StandardCharsets.UTF_8));
			}
		}
		return ops;
	}

	private static Value.Obj mutateModel(Value.Obj tbl, Random rng) {
		Value.Obj copy = Value.obj();
		if (rng.nextInt(4) == 0) copy.put("new_" + rng.nextInt(3), randomVal(rng));
		for (var e : tbl.members().entrySet()) {
			if (rng.nextInt(6) != 0) copy.put(e.getKey(), mutateValue(e.getValue(), rng));
		}
		return copy;
	}

	private static Value mutateValue(Value v, Random rng) {
		if (v instanceof Value.Obj sub && rng.nextInt(10) != 0) return mutateModel(sub, rng);
		if (v instanceof Value.Arr arr && rng.nextInt(10) != 0) {
			Value.Arr next = Value.arr();
			for (Value item : arr.elements()) {
				if (rng.nextInt(3) != 0) next.add(rng.nextInt(3) == 0 ? mutateValue(item, rng) : item);
				if (rng.nextInt(8) == 0) next.add(randomVal(rng));
			}
			if (rng.nextInt(3) == 0) next.add(randomVal(rng));
			return next;
		}
		return rng.nextInt(3) == 0 ? randomVal(rng) : v;
	}

	private static Value.Obj merged(Value.Obj current, Value.Obj added) {
		Value.Obj out = current.copy();
		added.members().forEach((key, value) -> out.put(key,
				current.get(key) instanceof Value.Obj have && value instanceof Value.Obj want ? merged(have, want) : value));
		return out;
	}

	private static void collectPaths(Value.Obj tbl, DocPath base,
			List<DocPath> members, List<DocPath> tables, List<DocPath> arrays) {
		for (var e : tbl.members().entrySet()) {
			DocPath p = base.appended(e.getKey());
			members.add(p);
			if (e.getValue() instanceof Value.Obj sub) {
				tables.add(p);
				collectPaths(sub, p, members, tables, arrays);
			} else if (e.getValue() instanceof Value.Arr arr) {
				arrays.add(p);
				for (int i = 0; i < arr.size(); i++) {
					if (arr.get(i) instanceof Value.Obj elemTbl) {
						DocPath ep = p.appended(i);
						tables.add(ep);
						collectPaths(elemTbl, ep, members, tables, arrays);
					}
				}
			}
		}
	}

	private static Value randomScalar(Random rng) {
		return switch (rng.nextInt(10)) {
			case 0 -> Value.str("mods/*.jar");
			case 1 -> Value.str("C:\\Users\\admin\\pack");
			case 2 -> Value.str("line1\nline2\t\"quoted\"");
			case 3 -> Value.integer(rng.nextBoolean() ? rng.nextInt(100) - 50 : Long.MAX_VALUE);
			case 4 -> Value.bool(rng.nextBoolean());
			case 5 -> {
				int f = rng.nextInt(4);
				yield switch (f) {
					case 0 -> Value.floating(Double.NaN);
					case 1 -> Value.floating(Double.POSITIVE_INFINITY);
					case 2 -> Value.floating(-0.0);
					default -> Value.floating(rng.nextInt(20) * 0.5);
				};
			}
			case 6 -> Value.localDate(LocalDate.of(2025, 12, 18));
			case 7 -> Value.localTime(LocalTime.of(14, 15, 30));
			case 8 -> Value.localDateTime(LocalDateTime.of(2025, 12, 18, 14, 15));
			default -> Value.offsetDateTime(OffsetDateTime.of(2025, 12, 18, 14, 15, 0, 0, ZoneOffset.UTC));
		};
	}

	private static Value randomVal(Random rng) {
		int pick = rng.nextInt(8);
		if (pick == 0) {
			Value.Arr arr = Value.arr();
			int n = rng.nextInt(3);
			for (int i = 0; i < n; i++) arr.add(randomScalar(rng));
			return arr;
		}
		if (pick == 1) {
			return Value.obj().put("x", randomScalar(rng));
		}
		return randomScalar(rng);
	}

	private static List<byte[]> loadCorpus() throws IOException {
		List<byte[]> out = new ArrayList<>();
		out.add("# automodpack\nmodpack-host = true\nbind-port = 25565\n\n[modpack.General.main]\nfrom-server = ['mods/*.jar', 'kubejs/**']\n"
				.getBytes(StandardCharsets.UTF_8));
		out.add("a.b = 1\nt = { x.y = 2 }\n[[arr]]\nk = 1\n\n[[arr]]\nk = 2\n".getBytes(StandardCharsets.UTF_8));
		Path manifest = SUITE_DIR.resolve("files-toml-1.1.0");
		if (Files.isRegularFile(manifest)) {
			for (String rel : Files.readAllLines(manifest, StandardCharsets.UTF_8)) {
				if (rel.startsWith("valid/") && rel.endsWith(".toml")) {
					out.add(Files.readAllBytes(SUITE_DIR.resolve(rel)));
				}
			}
		}
		return out;
	}

	private static byte[] mutate(byte[] src, Random rng) {
		byte[] buf = src.clone();
		int edits = 1 + rng.nextInt(3);
		for (int e = 0; e < edits; e++) {
			int kind = rng.nextInt(5);
			if (kind == 0 && buf.length > 0) {
				buf[rng.nextInt(buf.length)] = randomByte(rng);
			} else if (kind == 1) {
				int idx = rng.nextInt(buf.length + 1);
				byte[] next = new byte[buf.length + 1];
				System.arraycopy(buf, 0, next, 0, idx);
				next[idx] = randomByte(rng);
				System.arraycopy(buf, idx, next, idx + 1, buf.length - idx);
				buf = next;
			} else if (kind == 2 && buf.length > 0) {
				int start = rng.nextInt(buf.length);
				int len = Math.min(1 + rng.nextInt(6), buf.length - start);
				byte[] next = new byte[buf.length - len];
				System.arraycopy(buf, 0, next, 0, start);
				System.arraycopy(buf, start + len, next, start, buf.length - start - len);
				buf = next;
			} else if (kind == 3 && buf.length > 1) {
				// Truncate at random offset
				buf = Arrays.copyOf(buf, rng.nextInt(buf.length));
			} else {
				// Nesting burst around boundary (250..265)
				int depth = 250 + rng.nextInt(16);
				return ("a = " + "[".repeat(depth) + "]".repeat(depth) + "\n").getBytes(StandardCharsets.UTF_8);
			}
		}
		return buf;
	}

	private static byte randomByte(Random rng) {
		byte[] interesting = {'[', ']', '{', '}', '=', '.', ',', '"', '\'', '#', '\\', '\n', '\r', '\t', ' ', 0, (byte) 0xFF, (byte) 0x80, (byte) 0xEF};
		if (rng.nextBoolean()) return interesting[rng.nextInt(interesting.length)];
		return (byte) rng.nextInt(256);
	}

	private static String preview(byte[] bytes) {
		int len = Math.min(bytes.length, 200);
		return new String(bytes, 0, len, StandardCharsets.UTF_8);
	}
}
