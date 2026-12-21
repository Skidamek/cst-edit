package pl.skidam.tomledit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the TOML example from {@code README.md}, so it always shows what the library really does. */
class ReadmeExamplesTest {
	@TempDir
	Path tempDir;

	@Test
	void tomlExampleProducesTheShownResult() throws Exception {
		String readme = Files.readString(Path.of("../README.md"), StandardCharsets.UTF_8);
		List<String> toml = blocks(readme, "toml");
		Path source = tempDir.resolve("ReadmeRunner.java");
		Files.writeString(source, """
				import pl.skidam.cstedit.*;
				import pl.skidam.tomledit.*;
				public final class ReadmeRunner {
				    public static byte[] run(byte[] bytes) {
				""" + blocks(readme, "java").get(0) + """
				        return updated;
				    }
				}
				""", StandardCharsets.UTF_8);
		int exit = ToolProvider.getSystemJavaCompiler().run(null, null, null,
				"-cp", System.getProperty("java.class.path"), "-d", tempDir.toString(), source.toString());
		assertEquals(0, exit, "README example does not compile");
		try (URLClassLoader loader = new URLClassLoader(new URL[] {tempDir.toUri().toURL()}, getClass().getClassLoader())) {
			byte[] updated = (byte[]) loader.loadClass("ReadmeRunner").getMethod("run", byte[].class)
					.invoke(null, (Object) toml.get(0).getBytes(StandardCharsets.UTF_8));
			assertEquals(toml.get(1), new String(updated, StandardCharsets.UTF_8));
		}
	}

	private static List<String> blocks(String text, String language) {
		return Pattern.compile("```" + language + "\\R(.*?)```", Pattern.DOTALL).matcher(text).results().map(m -> m.group(1)).toList();
	}
}
