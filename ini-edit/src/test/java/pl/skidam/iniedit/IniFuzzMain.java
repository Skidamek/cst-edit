package pl.skidam.iniedit;

import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.ParseResult;
import pl.skidam.cstedit.Value;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Fuzz runner for {@code :ini-edit:fuzz}: byte mutations, and random edits checked against a plain model. */
public final class IniFuzzMain {
	private static final String[] CORPUS = {
		"",
		"a=1\nb = two\n\n# note\nc=",
		"\uFEFFautoJump:false\r\nresourcePacks:[\"vanilla\",\"file/x.zip\"]\nkey_key.attack:key.mouse.left\r\n",
		"; top\n[audio]\n\tvolume = 80 \n\tdevice =\n\n// second\n[chat]\nenabled=true\n[audio]\nmuted=false",
		"root=0\n\n[a]\n[b]\nk=v\n"
	};
	private static final String[] TOKENS = {"=", ":", "[", "]", "#", ";", "//", "\n", "\r\n", "\r", " ", "\t", "a", "b", "{", "\"", "é", "\uFEFF"};
	private static final String[] KEYS = {"a", "b", "volume", "chat", "root", "new key", "x.y"};
	private static final String[] VALUES = {"", "1", "0.5", "a b", "x=y", "p:q", "[1,2]", "# no", "é"};

	private IniFuzzMain() {}

	public static void main(String[] args) {
		long seed = Long.parseLong(System.getProperty("iniedit.seed", "0"));
		int iters = Integer.parseInt(System.getProperty("iniedit.iters", "50000"));
		System.out.println("ini-edit fuzz OK: " + iters + " iters (" + run(seed, iters) + " valid, seed=" + seed + ")");
	}

	static int run(long seed, int iters) {
		Random rng = new Random(seed);
		int valid = 0;
		for (int i = 0; i < iters; i++) {
			String text = CORPUS[rng.nextInt(CORPUS.length)];
			for (int n = rng.nextInt(4); n > 0; n--) {
				int from = rng.nextInt(text.length() + 1);
				int to = Math.min(text.length(), from + rng.nextInt(3));
				text = text.substring(0, from) + TOKENS[rng.nextInt(TOKENS.length)] + text.substring(to);
			}
			byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
			ParseResult<IniDocument> parsed = IniEdit.parse(bytes);
			if (!parsed.isOk()) continue;
			valid++;
			check(Arrays.equals(bytes, parsed.document().text()), "roundtrip", text);
			for (int n = 0; n < 5; n++) edit(parsed.document(), rng);
		}
		return valid;
	}

	private static void edit(IniDocument doc, Random rng) {
		Value.Obj model = doc.tree();
		String before = doc.textString();
		List<String> sections = new ArrayList<>();
		model.members().forEach((key, value) -> {
			if (value instanceof Value.Obj) sections.add(key);
		});
		boolean root = sections.isEmpty() || rng.nextBoolean();
		DocPath parent = root ? DocPath.root() : DocPath.of(sections.get(rng.nextInt(sections.size())));
		Value.Obj members = root ? model : (Value.Obj) model.get(parent);
		String key = members.isEmpty() || rng.nextInt(3) == 0 ? KEYS[rng.nextInt(KEYS.length)]
				: List.copyOf(members.members().keySet()).get(rng.nextInt(members.size()));
		DocPath path = parent.appended(key);
		Value value = Value.str(VALUES[rng.nextInt(VALUES.length)]);
		boolean exists = members.get(key) != null;
		boolean replaced = false;
		try {
			if (!exists) {
				if (root && rng.nextInt(4) == 0) value = Value.obj().put("k", value);
				doc.insertMember(parent, key, value, rng.nextInt(3) == 0 ? "note" : null);
				members.put(key, value);
			} else if (rng.nextInt(3) == 0) {
				doc.remove(path);
				model = without(model, path);
			} else if (members.get(key) instanceof Value.Str) {
				doc.set(path, value);
				members.put(key, value);
				replaced = true;
			}
		} catch (EditException refused) {
			check(before.equals(doc.textString()), "rollback", before);
			return;
		}
		check(model.equals(doc.tree()), "model mismatch after editing " + path, before + "\n----\n" + doc.textString());
		if (replaced) {
			String[] old = before.split("(?<=\\n)|(?<=\\r)(?!\\n)", -1);
			String[] now = doc.textString().split("(?<=\\n)|(?<=\\r)(?!\\n)", -1);
			int changed = 0;
			for (int i = 0; i < old.length; i++) if (!old[i].equals(now[i])) changed++;
			check(old.length == now.length && changed <= 1, "set touched other lines", before);
		}
	}

	private static Value.Obj without(Value.Obj from, DocPath path) {
		Value.Obj out = Value.obj();
		from.members().forEach((key, value) -> {
			boolean onPath = path.segments().get(0).equals(DocPath.of(key).last());
			if (!onPath) out.put(key, value);
			else if (path.size() > 1) out.put(key, without((Value.Obj) value, new DocPath(path.segments().subList(1, path.size()))));
		});
		return out;
	}

	private static void check(boolean ok, String what, String text) {
		if (!ok) throw new AssertionError(what + ":\n" + text);
	}
}
