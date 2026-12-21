package pl.skidam.jsonedit;

import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.ParseResult;
import pl.skidam.cstedit.ReconcilePolicy;
import pl.skidam.cstedit.Value;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

class JsonEditPropertyTest {
	private static final String[] SEEDS = {
		"{\"a\":1,\"b\":[1,2,3],\"nested\":{\"x\":true,\"y\":null}}",
		"{\n  \"a\": 1,\n  \"b\": [\n    \"one\",\n    \"two\"\n  ],\n  \"nested\": {\n    \"x\": false\n  }\n}\n",
		"{\n  // header\n  \"a\": 1, // inline\n  \"b\": [\n    // first\n    10,\n    20,\n  ],\n  \"nested\": {\n    \"x\": \"hi\",\n  },\n}\n",
		"{\n  // json5 fixture\n  alpha: 'hello',\n  beta: [1, 2, 3,],\n  nested: {\n    flag: true,\n  },\n}\n"
	};

	@Test
	void randomEditSequencesAlwaysReparseAndStayIdempotent() {
		Random rng = new Random(0x5EED_42L);
		for (int s = 0; s < SEEDS.length; s++) {
			for (int trial = 0; trial < 20; trial++) {
				JsonDocument doc = JsonEdit.parseAuto(SEEDS[s]).document();
				JsonDialect dialect = doc.dialect();
				for (int step = 0; step < 25; step++) {
					applyRandomOp(doc, dialect, rng);
					byte[] bytes = doc.text();
					ParseResult<JsonDocument> reparsed = JsonEdit.parse(bytes, dialect);
					assertTrue(reparsed.isOk(), () -> "reparse failed: " + reparsed.error() + "\n" + doc.textString());
					assertEquals(doc.tree(), reparsed.document().tree());
				}
			}
		}
	}

	private static void applyRandomOp(JsonDocument doc, JsonDialect dialect, Random rng) {
		Value.Obj tree = doc.tree();
		List<DocPath> allPaths = new ArrayList<>();
		List<DocPath> objPaths = new ArrayList<>();
		List<DocPath> arrPaths = new ArrayList<>();
		objPaths.add(DocPath.root());
		collectPaths(DocPath.root(), tree, allPaths, objPaths, arrPaths);

		int op = rng.nextInt(8);
		switch (op) {
			case 0 -> { // set existing path + idempotence
				if (allPaths.isEmpty()) return;
				DocPath p = allPaths.get(rng.nextInt(allPaths.size()));
				Value v = randomScalar(rng);
				doc.set(p, v);
				byte[] once = doc.text();
				doc.set(p, v);
				assertArrayEquals(once, doc.text());
			}
			case 1 -> { // insertMember
				DocPath parent = objPaths.get(rng.nextInt(objPaths.size()));
				String key = "k" + rng.nextInt(12);
				if (doc.has(parent.appended(key))) return;
				String comment = dialect.comments() && rng.nextBoolean() ? "note " + rng.nextInt(5) : null;
				doc.insertMember(parent, key, randomValue(rng, 1), comment);
			}
			case 2 -> { // remove member + idempotence
				List<DocPath> keys = allPaths.stream().filter(p -> p.last() instanceof DocPath.Segment.Key).toList();
				if (keys.isEmpty()) return;
				DocPath target = keys.get(rng.nextInt(keys.size()));
				doc.remove(target);
				byte[] once = doc.text();
				doc.remove(target);
				assertArrayEquals(once, doc.text());
			}
			case 3 -> { // arrayInsert
				if (arrPaths.isEmpty()) return;
				DocPath arrPath = arrPaths.get(rng.nextInt(arrPaths.size()));
				Value.Arr arr = (Value.Arr) tree.get(arrPath);
				if (arr == null) return;
				doc.arrayInsert(arrPath, rng.nextInt(arr.size() + 1), randomScalar(rng));
			}
			case 4 -> { // arrayRemove
				if (arrPaths.isEmpty()) return;
				DocPath arrPath = arrPaths.get(rng.nextInt(arrPaths.size()));
				Value.Arr arr = (Value.Arr) tree.get(arrPath);
				if (arr == null || arr.isEmpty()) return;
				doc.arrayRemove(arrPath, rng.nextInt(arr.size()));
			}
			case 5 -> { // ensure + idempotence
				DocPath parent = objPaths.get(rng.nextInt(objPaths.size()));
				DocPath target = parent.appended("e" + rng.nextInt(8));
				Value v = randomScalar(rng);
				doc.ensure(target, v, dialect.comments() ? "ensured" : null);
				byte[] once = doc.text();
				doc.ensure(target, v, dialect.comments() ? "ensured" : null);
				assertArrayEquals(once, doc.text());
			}
			case 6 -> { // rename within parent
				List<DocPath> keys = allPaths.stream().filter(p -> p.last() instanceof DocPath.Segment.Key).toList();
				if (keys.isEmpty()) return;
				DocPath from = keys.get(rng.nextInt(keys.size()));
				DocPath to = from.parent().appended("r" + rng.nextInt(10));
				if (from.equals(to)) return;
				doc.rename(from, to);
			}
			default -> { // reconcile
				Value.Obj next = tree.copy();
				for (String key : next.members().keySet().stream().toList()) {
					if (next.get(key) instanceof Value.Arr arr && rng.nextBoolean()) {
						Value.Arr updated = Value.arr();
						for (Value e : arr.elements()) {
							if (rng.nextInt(3) != 0) updated.add(e);
						}
						if (rng.nextBoolean()) updated.add(randomScalar(rng));
						next.put(key, updated);
					}
				}
				doc.reconcile(next, rng.nextBoolean() ? ReconcilePolicy.SYNC : ReconcilePolicy.INSERT_ONLY);
			}
		}
	}

	private static void collectPaths(
			DocPath prefix, Value val, List<DocPath> all, List<DocPath> objs, List<DocPath> arrs) {
		if (val instanceof Value.Obj obj) {
			for (Map.Entry<String, Value> e : obj.members().entrySet()) {
				DocPath p = prefix.appended(e.getKey());
				all.add(p);
				if (e.getValue() instanceof Value.Obj) objs.add(p);
				if (e.getValue() instanceof Value.Arr) arrs.add(p);
				collectPaths(p, e.getValue(), all, objs, arrs);
			}
		} else if (val instanceof Value.Arr arr) {
			for (int i = 0; i < arr.size(); i++) {
				DocPath p = prefix.appended(i);
				all.add(p);
				if (arr.get(i) instanceof Value.Obj) objs.add(p);
				if (arr.get(i) instanceof Value.Arr) arrs.add(p);
				collectPaths(p, arr.get(i), all, objs, arrs);
			}
		}
	}

	private static Value randomValue(Random rng, int depth) {
		if (depth > 0 && rng.nextInt(4) == 0) {
			return Value.arr(randomScalar(rng), randomScalar(rng));
		}
		return randomScalar(rng);
	}

	private static Value randomScalar(Random rng) {
		return switch (rng.nextInt(5)) {
			case 0 -> Value.str("v" + rng.nextInt(20));
			case 1 -> Value.integer(rng.nextInt(200) - 100);
			case 2 -> Value.floating((rng.nextInt(200) - 100) / 4.0);
			case 3 -> Value.bool(rng.nextBoolean());
			default -> Value.nil();
		};
	}
}
