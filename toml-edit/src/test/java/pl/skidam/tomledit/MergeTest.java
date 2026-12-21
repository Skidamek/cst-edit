package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MergeTest {

	private static TomlDocument doc(String src) {
		return TomlEdit.parse(src.getBytes(StandardCharsets.UTF_8)).document();
	}

	private static String text(Document doc) {
		return doc.text();
	}

	@Test
	void updatesAndAddsMembersAndCommentsOnlyWhatItAdds() {
		TomlDocument doc = doc("[a]\nx = 1 # keep\n");
		Value.Obj additions = Value.obj()
				.put("x", Value.integer(2))
				.put("y", Value.integer(3))
				.put("sub", Value.obj()
						.put("z", Value.integer(4))
						.put("nested", Value.obj().put("w", Value.integer(5))));
		Comments comments = Comments.builder()
				.put(DocPath.of("a", "x"), "doc x")
				.put(DocPath.of("a", "y"), "doc y")
				.put(DocPath.of("a", "sub"), "doc sub")
				.put(DocPath.of("a", "sub", "z"), "doc z")
				.put(DocPath.of("a", "sub", "nested"), "doc nested")
				.put(DocPath.of("a", "sub", "nested", "w"), "doc w")
				.build();

		doc.merge(DocPath.of("a"), additions, comments);

		String out = text(doc);
		assertTrue(out.startsWith("[a]\nx = 2 # keep\n"), out);
		assertTrue(out.contains("# doc y\ny = 3"), out);
		assertTrue(out.contains("# doc sub\n[a.sub]"), out);
		assertTrue(out.contains("# doc z\nz = 4"), out);
		assertTrue(out.contains("# doc nested\n[a.sub.nested]"), out);
		assertTrue(out.contains("# doc w\nw = 5"), out);
	}

	@Test
	void repeatedMergeChangesNothingAndKeepsUserComments() {
		TomlDocument doc = doc("[a]\n# user note\ny = 3\n");
		Value.Obj additions = Value.obj().put("y", Value.integer(3));
		Comments comments = Comments.builder().put(DocPath.of("a", "y"), "schema y").build();

		doc.merge(DocPath.of("a"), additions, comments);
		byte[] once = doc.bytes();
		doc.merge(DocPath.of("a"), additions, comments);

		assertTrue(text(doc).contains("# user note\ny = 3"), text(doc));
		assertArrayEquals(once, doc.bytes());
	}

	@Test
	void createsMissingParentsWithTheirComments() {
		TomlDocument empty = doc("");
		Comments comments = Comments.builder()
				.put(DocPath.of("outer"), "outer doc")
				.put(DocPath.of("outer", "inner"), "inner doc")
				.put(DocPath.of("outer", "inner", "k"), "k doc")
				.build();

		empty.merge(DocPath.of("outer", "inner"), Value.obj().put("k", Value.integer(1)), comments);
		assertEquals("# outer doc\n[outer]\n\n# inner doc\n[outer.inner]\n# k doc\nk = 1\n", text(empty));
	}

	@Test
	void keysTheTreeDoesNotMentionStay() {
		TomlDocument doc = doc("# user file\nbind-port = 25565\nfuture-option = \"keep-me\"\n");
		doc.merge(Value.obj().put("bind-port", Value.integer(25566)).put("new", Value.bool(true)));
		assertEquals("# user file\nbind-port = 25566\nfuture-option = \"keep-me\"\nnew = true\n", doc.text());
	}
}
