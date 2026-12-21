package pl.skidam.jsonedit;

import pl.skidam.cstedit.ParseResult;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

/** Standalone byte-mutation fuzz runner for {@code :json-edit:fuzz}. */
public final class JsonFuzzMain {
	private static final String[] CORPUS = {
		"{}",
		"[]",
		"{\"a\":1,\"b\":[true,false,null,\"hi\"]}",
		"// comment\n{\"a\": 1, \"b\": [1, 2,],}\n",
		"{unquoted: 'str', hex: 0x1F, num: +.5, inf: Infinity,}\n"
	};

	private JsonFuzzMain() {}

	public static void main(String[] args) {
		long seed = Long.parseLong(System.getProperty("jsonedit.seed", "0"));
		int iters = Integer.parseInt(System.getProperty("jsonedit.iters", "50000"));
		Random rng = new Random(seed);
		byte[][] corpusBytes = new byte[CORPUS.length][];
		for (int i = 0; i < CORPUS.length; i++) {
			corpusBytes[i] = CORPUS[i].getBytes(StandardCharsets.UTF_8);
		}
		int ok = 0;
		for (int i = 0; i < iters; i++) {
			byte[] base = corpusBytes[rng.nextInt(corpusBytes.length)];
			byte[] mutated = mutate(base, rng);
			ParseResult<JsonDocument> res = JsonEdit.parseAuto(mutated);
			if (res.isOk()) {
				ok++;
				if (!Arrays.equals(mutated, res.document().text())) {
					throw new AssertionError("roundtrip mismatch at iter " + i);
				}
			}
		}
		System.out.println("json-edit fuzz OK: " + iters + " iters (" + ok + " valid, seed=" + seed + ")");
	}

	private static byte[] mutate(byte[] src, Random rng) {
		byte[] out = src.clone();
		if (out.length == 0) return out;
		int mutations = 1 + rng.nextInt(3);
		for (int m = 0; m < mutations; m++) {
			int idx = rng.nextInt(out.length);
			out[idx] = (byte) rng.nextInt(256);
		}
		return out;
	}
}
