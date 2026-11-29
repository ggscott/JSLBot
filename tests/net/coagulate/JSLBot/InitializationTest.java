package net.coagulate.JSLBot;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Also runnable against the packaged jar without starting a bot or requiring JUnit at runtime. */
public class InitializationTest {
	private static JSLBot initialize() {
		LLCATruster.doNotUse();
		Configuration config=new TransientConfiguration();
		config.put("firstname","Offline");
		config.put("lastname","Initialization");
		config.put("handlers","CnC,Sink,Health,Regions,Teleportation,Agent,Objects,Groups,Inventory,Auditor,Prims");
		config.put("CnC.authoriser","DenyAll");
		JSLBot bot=new JSLBot(config);
		bot.brain().prepare();
		if (!bot.getHandler("Auditor").getClass().getName().equals("net.coagulate.JSLBot.Handlers.Auditor")||
		    bot.api().prims()==null||bot.brain().getCommand("startAudit")==null||bot.brain().getCommand("hudCapture")==null) {
			throw new IllegalStateException("Auditor and Prims must initialize and register together");
		}
		return bot;
	}
	@Test void developHandlersAndPrimsInitializeWithoutLogin() {
		assertDoesNotThrow(InitializationTest::initialize);
	}
	public static void main(String[] args) {
		JSLBot bot=initialize();
		for (String name:new String[]{"Auditor","Prims"}) {
			String location=bot.getHandler(name).getClass().getProtectionDomain().getCodeSource().getLocation().toString();
			if (!location.endsWith(".jar")) { throw new IllegalStateException(name+" was not loaded from the packaged jar: "+location); }
			System.out.println(name+" initialized from "+location);
		}
		System.out.println("Offline packaged initialization passed; no bot start/run/login invoked.");
	}
}
