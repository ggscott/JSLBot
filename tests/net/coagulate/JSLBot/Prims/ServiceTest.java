package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.Handlers.Prims;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ServiceTest {
	@TempDir Path directory;
	static JSLBot offlineBot() throws ReflectiveOperationException {
		LLCATruster.doNotUse();
		Map<String,String> values=new HashMap<>(Map.of("handlers","CnC,Objects,Prims,Inventory",
			"firstname","Offline","lastname","Test","CnC.authoriser","DenyAll"));
		Configuration config=new Configuration() {
			public String get(String key) { return values.get(key); }
			public void put(String key,String value) { values.put(key,value); }
			public Set<String> get() { return Set.copyOf(values.keySet()); }
			public String dump() { return ""; }
			public boolean persistent() { return false; }
		};
		JSLBot bot=new JSLBot(config);
		// Populate reflection dispatch without starting threads or logging in.
		var prepare=Brain.class.getDeclaredMethod("prepare"); prepare.setAccessible(true); prepare.invoke(bot.brain());
		bot.getLogger("CommandEvent.hudDiff").setLevel(java.util.logging.Level.OFF);
		bot.getLogger("CommandEvent.objectReturn").setLevel(java.util.logging.Level.OFF);
		return bot;
	}
	@Test void commandsRegisterAndPreviewDoesNotNeedAConnection() throws Exception {
		JSLBot bot=offlineBot();
		Prims prims=bot.api().prims();
		var update=new Layout.Edit("update",2,LayoutTest.CHILD,"changed",null,null,null,null,null,null,null);
		var preview=prims.apply(LayoutTest.snapshot(),new Layout.Document(1,LayoutTest.ROOT,List.of(update)),Prims.Options.preview());
		assertTrue(preview.preview()); assertEquals(1,preview.changes().size());
		assertEquals(List.of("execute true"),preview.requiredConfirmations());
		assertTrue(prims.installHelper(LayoutTest.ROOT,false,false).startsWith("Preview"));
		assertTrue(prims.taskRemove(LayoutTest.ROOT,LayoutTest.CHILD,false,false).startsWith("Preview"));
		assertTrue(bot.brain().getCommands().contains("hudcapturecommand"));
		CommandEvent legacy=new CommandEvent(bot,null,"objectReturn",Map.of("primuuid",LayoutTest.ROOT),null);
		assertTrue(legacy.execute().startsWith("Preview"));
		CommandEvent unconfirmed=new CommandEvent(bot,null,"objectReturn",Map.of("primuuid",LayoutTest.ROOT,"execute","true"),null);
		assertTrue(unconfirmed.execute().contains("confirmDelete"));
	}
	@Test void remoteCallerCannotSpoofLocalFileProvenance() throws Exception {
		JSLBot bot=offlineBot();
		Path before=directory.resolve("baseline.json"),patch=directory.resolve("layout.json");
		Files.writeString(before,Layout.JSON.toJson(LayoutTest.snapshot()));
		Files.writeString(patch,Layout.JSON.toJson(new Layout.Document(1,LayoutTest.ROOT,List.of())));
		Map<String,String> params=Map.of("baseline",before.toString(),"layout",patch.toString());
		CommandEvent remote=new CommandEvent(bot,null,"hudDiff",params,null);
		remote.invokerUsername("Local Console Input");
		assertTrue(remote.execute().contains("restricted"));
		CommandEvent local=new CommandEvent(bot,null,"hudDiff",params,null); local.localConsole(true);
		assertEquals("[]",local.execute());
	}
}
