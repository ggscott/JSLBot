package net.coagulate.JSLBot.Prims;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class FirestormScriptTest {
	private static final String INCLUDE="#include \"GPHUD/LSL/LSHUD_Inventory.lsl\"";
	private static final String BODY="default { state_entry() { llOwnerSay(\"ready\"); } }\n";

	@Test void packagedFileReopensAsExactBuildInputWhileCompilerSeesOnlyExpansion(@TempDir Path dir) throws Exception {
		String editor="// /| *| /* escaped */ \u03bb\r\n"+INCLUDE+"\r\n#define OPTION 1";
		Path wrapper=dir.resolve("editor.lsl"),expansion=dir.resolve("built.lsl"),asset=dir.resolve("upload.lsl");
		Files.writeString(wrapper,editor); Files.writeString(expansion,BODY);
		String[] args={wrapper.toString(),expansion.toString(),asset.toString()};
		FirestormScript.main(args);
		String saved=Files.readString(asset);
		// Independent Firestorm decode rules: byte-zero prefix, first exact end marker, then unescape.
		String start="//start_unprocessed_text\n/*",end="*/\n//end_unprocessed_text";
		assertTrue(saved.startsWith(start));
		assertEquals(editor,saved.substring(start.length(),saved.indexOf(end)).replaceAll("([/*])\\|","$1"));
		// This fixture has no comments or comment-like strings in its executable LSL.
		assertEquals(BODY,saved.replaceAll("(?s)/\\*.*?\\*/","").replaceAll("(?m)^//[^\\n]*\\n","").stripLeading());
		assertThrows(FileAlreadyExistsException.class,()->FirestormScript.main(args));
	}

	@Test void nativeFileIsRetainedIncludingMetadataButMustMatchTheSelectedBuildInput() {
		String original="/*note*/\n"+INCLUDE+"\n";
		String nativeAsset="//start_unprocessed_text\n/*/|*note*|/\n"+INCLUDE+"\n*/\n//end_unprocessed_text\n"+
			"//nfo_preprocessor_version 0\n//program_version Firestorm\n//last_compiled fixture\n//mono\n\n\n"+BODY;
		assertEquals(nativeAsset,FirestormScript.pack(original,nativeAsset));
		assertThrows(IllegalArgumentException.class,()->FirestormScript.pack(INCLUDE,nativeAsset));
	}

	@Test void guardRejectsDirectivesOutsideAnIntactHeaderAndChecksTheCombinedByteLimit() {
		String packed=FirestormScript.pack(INCLUDE,BODY);
		for (String invalid:new String[]{INCLUDE, "# define X 1\n"+BODY,
			packed.replace(BODY,"# include \"missing.lsl\"\n"+BODY),
			packed.replace(INCLUDE,"*/\n"+INCLUDE+"\n/*"),packed.replace("*/\n//end","//end"),
			packed.replace("//start_unprocessed_text\n","//start_unprocessed_text\r\n"),
			packed.replace(BODY,""),packed.replace(BODY,"\0"+BODY)}) {
			assertThrows(IllegalArgumentException.class,()->FirestormScript.validate(invalid));
		}
		assertThrows(IllegalArgumentException.class,()->FirestormScript.pack(INCLUDE,"\u03bb".repeat(499_999)));
	}
}
