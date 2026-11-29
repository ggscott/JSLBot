package net.coagulate.JSLBot.LLSD;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ScriptBooleanTest {
	@Test void numericCompilerStatusIsNotInverted() {
		LLSDMap map=(LLSDMap)new LLSD("<llsd><map><key>compiled</key><boolean>1</boolean></map></llsd>").getFirst();
		assertTrue(((LLSDBoolean)map.get("compiled")).get());
		map=(LLSDMap)new LLSD("<llsd><map><key>compiled</key><boolean>0</boolean></map></llsd>").getFirst();
		assertFalse(((LLSDBoolean)map.get("compiled")).get());
	}
}
