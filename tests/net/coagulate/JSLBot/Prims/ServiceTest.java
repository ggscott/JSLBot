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
		assertTrue(preview.executionBlockers().isEmpty());
		assertTrue(prims.installHelper(LayoutTest.ROOT,false,false).startsWith("Preview"));
		assertTrue(prims.taskRemove(LayoutTest.ROOT,LayoutTest.CHILD,false,false).startsWith("Preview"));
		assertTrue(bot.brain().getCommands().contains("hudcapturecommand"));
		CommandEvent legacy=new CommandEvent(bot,null,"objectReturn",Map.of("primuuid",LayoutTest.ROOT),null);
		assertTrue(legacy.execute().startsWith("Preview"));
		CommandEvent unconfirmed=new CommandEvent(bot,null,"objectReturn",Map.of("primuuid",LayoutTest.ROOT,"execute","true"),null);
		assertTrue(unconfirmed.execute().contains("confirmDelete"));
	}
	static Layout.Edit addition(int link) {
		return new Layout.Edit("add",link,null,"new"+link,null,new Layout.Vec(0,0,0),
		                       new Layout.Rotation(0,0,0,1),new Layout.Vec(1,1,1),null,null,null);
	}
	static Layout.Snapshot baseline(int count) {
		List<Layout.Prim> prims=new ArrayList<>();
		for (int i=1;i<=count;i++) { prims.add(LayoutTest.prim(i,String.format("00000000-0000-0000-0000-%012d",i))); }
		return new Layout.Snapshot(1,LayoutTest.ROOT,null,0,1,"offline",1,count,prims);
	}
	@Test void protectedHudAppendIsBlockedBeforeSessionCaptureOrMutationEvenWithAllConfirmations() throws Exception {
		JSLBot bot=offlineBot();
		Prims prims=new Prims(bot,new TransientConfiguration()) {
			@Override public synchronized Layout.Snapshot captureHUD(String root,String state) {
				fail("Blocked append must not even capture live state"); return null;
			}
		};
		var before=baseline(78);
		var layout=new Layout.Document(1,LayoutTest.ROOT,List.of(addition(79),addition(80),addition(81),addition(82)));
		var preview=prims.apply(before,layout,Prims.Options.preview());
		assertEquals(4,preview.changes().size()); assertEquals(before,preview.snapshot());
		assertEquals(1,preview.executionBlockers().size());
		assertTrue(Layout.JSON.toJson(preview).contains("executionBlockers"));
		assertTrue(preview.executionBlockers().get(0).contains("Protected append unsupported"));
		var confirmed=new Prims.Options(true,true,true,true);
		assertTrue(assertThrows(IllegalArgumentException.class,()->prims.apply(before,layout,confirmed))
		           .getMessage().contains("Protected append unsupported"));
		assertTrue(prims.linkExisting(before,LayoutTest.CHILD,Prims.Options.preview()).startsWith("BLOCKED preview"));
		assertTrue(assertThrows(IllegalArgumentException.class,()->prims.linkExisting(before,LayoutTest.CHILD,confirmed))
		           .getMessage().contains("Protected append unsupported"));
	}
	@Test void onlySingleChildOnSinglePrimRootHasAnUnblockedLinkPreview() throws Exception {
		Prims prims=offlineBot().api().prims();
		var one=baseline(1);
		assertTrue(prims.apply(one,new Layout.Document(1,LayoutTest.ROOT,List.of(addition(2))),
		                       Prims.Options.preview()).executionBlockers().isEmpty());
		assertTrue(prims.linkExisting(one,LayoutTest.CHILD,Prims.Options.preview()).contains("at link 2"));
		assertFalse(prims.apply(one,new Layout.Document(1,LayoutTest.ROOT,List.of(addition(2),addition(3))),
		                        Prims.Options.preview()).executionBlockers().isEmpty());
		var mixed=new Layout.Document(1,LayoutTest.ROOT,List.of(
			new Layout.Edit("update",2,LayoutTest.CHILD,"changed",null,null,null,null,null,null,null),addition(3)));
		assertFalse(prims.apply(baseline(2),mixed,Prims.Options.preview()).executionBlockers().isEmpty());
		assertThrows(IllegalArgumentException.class,()->prims.apply(baseline(2),mixed,new Prims.Options(true,true,true,true)));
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
