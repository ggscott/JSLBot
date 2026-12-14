package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Prims.HudScriptBuild;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class HudScriptBuildTest {
	private static final String SECRET="synthetic-secret-42";
	@TempDir Path root;

	private void fixture(String script,String key) throws IOException {
		Files.writeString(root.resolve("configuration.lsl"),"#define COMMS_DEVKEY \""+key+"\"\n");
		Files.writeString(root.resolve("hud.lsl"),script);
	}
	private static String source(String extra) {
		return "#include \"configuration.lsl\"\n"+extra+
			"\ndefault { state_entry() { string value=COMMS_DEVKEY; } }\n";
	}
	@Test void syntheticPreviewExpandsIncludesWithoutExposingSourceOrKey() throws Exception {
		fixture(source("#define ENABLED\n#ifdef ENABLED\ninteger n=1;\n#else\nbroken\n#endif"),SECRET);
		HudScriptBuild.Receipt receipt=HudScriptBuild.run(root,"hud.lsl",false,null);
		assertEquals(2,receipt.includes().size());
		assertEquals(64,receipt.sourceSha256().length());
		assertFalse(receipt.toString().contains(SECRET));
	}
	@Test void missingEmptyAndPlaceholderKeysFailClosed() throws Exception {
		fixture(source(""),SECRET);
		Files.delete(root.resolve("configuration.lsl"));
		assertThrows(IOException.class,()->HudScriptBuild.run(root,"hud.lsl",false,null));
		for (String key:new String[]{"","xxxxxxxxxxxx","placeholder","your-key"}) {
			fixture(source(""),key);
			IOException failure=assertThrows(IOException.class,()->HudScriptBuild.run(root,"hud.lsl",false,null));
			if (!key.isEmpty()) { assertFalse(failure.getMessage().contains(key)); }
		}
	}
	@Test void activeOrIndeterminateDebugIsRejectedButInactiveDebugIsAllowed() throws Exception {
		fixture(source("#define DEBUG_JSON"),SECRET);
		assertTrue(assertThrows(IOException.class,()->HudScriptBuild.run(root,"hud.lsl",false,null)).getMessage().contains("DEBUG_JSON"));
		fixture(source("#if MAYBE\n#define DEBUG_JSON\n#endif"),SECRET);
		assertThrows(IOException.class,()->HudScriptBuild.run(root,"hud.lsl",false,null));
		fixture(source("#ifdef DISABLED\n#define DEBUG_JSON\n#endif"),SECRET);
		assertDoesNotThrow(()->HudScriptBuild.run(root,"hud.lsl",false,null));
	}
	@Test void unsupportedExtensionsAndEarlierPlaceholderKeyAreRejectedBeforeUpload() throws Exception {
		for (String extra:new String[]{"#define USE_SWITCHES", "switch (1) {}", "integer n=values[0];", "#define JOIN(a,b) a##b"}) {
			fixture(source(extra),SECRET);
			assertThrows(IOException.class,()->HudScriptBuild.run(root,"hud.lsl",true,file->fail("must not upload")));
		}
		fixture(source(""),SECRET);
		Files.writeString(root.resolve("configuration.lsl"),
			"#define COMMS_DEVKEY \"xxxxxxxx\"\n#define COMMS_DEVKEY \""+SECRET+"\"\n");
		assertThrows(IOException.class,()->HudScriptBuild.run(root,"hud.lsl",false,null));
		fixture(source("list test() { return [1]; }\nstring label=\"switch (x) and values[0]\";"),SECRET);
		assertDoesNotThrow(()->HudScriptBuild.run(root,"hud.lsl",false,null));
	}
	@Test void macrosDoNotRewriteStringsCommentsOrNumericTokens() throws Exception {
		fixture(source("#define xFF 17\n#define NAME 12\n/* #define DEBUG_JSON */\n"+
			"integer n=0xFF; string text=\"NAME\"; // NAME\ninteger m=NAME;"),SECRET);
		HudScriptBuild.run(root,"hud.lsl",true,file->{
			String expanded=Files.readString(file);
			assertTrue(expanded.contains("integer n=0xFF; string text=\"NAME\";"));
			assertTrue(expanded.contains("integer m=12;"));
			return true;
		});
	}
	@Test void privateTemporarySourceIsRemovedOnSuccessAndFailureAndDiagnosticsAreRedacted() throws Exception {
		fixture(source(""),SECRET);
		AtomicReference<Path> path=new AtomicReference<>();
		HudScriptBuild.Receipt receipt=HudScriptBuild.run(root,"hud.lsl",true,file->{
			path.set(file);
			assertFalse(file.startsWith(root));
			assertTrue(Files.readString(file).contains(SECRET));
			return true;
		});
		assertFalse(Files.exists(path.get())); assertFalse(receipt.toString().contains(SECRET));
		IOException failure=assertThrows(IOException.class,()->HudScriptBuild.run(root,"hud.lsl",true,file->{
			path.set(file); throw new IOException(SECRET);
		}));
		assertFalse(Files.exists(path.get())); assertFalse(failure.toString().contains(SECRET));
		assertNull(failure.getCause());
	}
}
