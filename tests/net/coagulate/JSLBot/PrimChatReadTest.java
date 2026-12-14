package net.coagulate.JSLBot;

import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Messages.ChatFromSimulator;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.Layout;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PrimChatReadTest {
	static class Service extends HudReadTest.TestPrims {
		long now=1_000_000_000L;
		Service(HudReadTest.OfflineBot bot) { super(bot,HudReadTest.config()); owner=HudReadTest.WEARER; }
		@Override protected long primChatNow() { return now; }
	}
	private static CommandEvent event(Service service,boolean local) {
		var event=new CommandEvent(service.client,service.client.region,"primChatRead",Map.of(),null);
		event.localConsole(local); return event;
	}
	private static Service service() throws Exception {
		var service=new Service(HudReadTest.fixture().bot());
		service.primReadCommand(event(service,true),HudReadTest.ROOT);
		return service;
	}
	private static void udp(Service service,Regional region,String source,int type,String text) {
		var packet=new ChatFromSimulator();
		packet.bchatdata.vsourceid=new LLUUID(source); packet.bchatdata.vchattype=new U8(type);
		packet.bchatdata.vmessage=new Variable2(text);
		service.chatFromSimulatorUDPImmediate(new UDPEvent(service.client,region,packet,"ChatFromSimulator"));
	}
	private static com.google.gson.JsonArray read(Service service) {
		return Layout.JSON.fromJson(service.primChatReadCommand(event(service,true),HudReadTest.ROOT,"[Proof]"),
			com.google.gson.JsonObject.class).getAsJsonArray("messages");
	}
	@Test void filtersExactRegionOwnedSourceTypeAndPrefixAcrossBothTransports() throws Exception {
		var s=service();
		udp(s,s.client.region,HudReadTest.ROOT,8,"[Proof] status");
		udp(s,new Circuit(s.client,"127.0.0.1",0,2L,null).regional(),HudReadTest.ROOT,8,"[Proof] wrong region");
		udp(s,s.client.region,HudReadTest.OWNER,8,"[Proof] foreign");
		udp(s,s.client.region,HudReadTest.ROOT,1,"[Proof] public");
		udp(s,s.client.region,HudReadTest.ROOT,8,"unrelated");
		var block=new LLSDMap(); block.put("SourceID",new LLSDUUID(new LLUUID(HudReadTest.ROOT)));
		block.put("Message",new LLSDString("[Proof] debug")); block.put("ChatType",new LLSDInteger(6));
		var array=new LLSDArray(); array.get().add(block);
		var body=new LLSDMap(); body.put("ChatData",array);
		s.chatFromSimulatorXMLImmediate(new XMLEvent(s.client,s.client.region,body,"ChatFromSimulator"));
		var result=read(s); assertEquals(2,result.size());
		assertEquals("OwnerSay",result.get(0).getAsJsonObject().get("type").getAsString());
		assertEquals("[Proof] debug",result.get(1).getAsJsonObject().get("text").getAsString());
	}
	@Test void rejectsNonlocalForeignTargetAndMissingPrefix() throws Exception {
		var s=service();
		assertThrows(IllegalArgumentException.class,()->s.primChatReadCommand(event(s,false),HudReadTest.ROOT,"[Proof]"));
		for (String prefix:new String[]{null,""," ","x".repeat(65),"bad\0"}) {
			assertThrows(IllegalArgumentException.class,()->s.primChatReadCommand(event(s,true),HudReadTest.ROOT,prefix));
		}
		s.owner=HudReadTest.OWNER;
		assertThrows(IllegalArgumentException.class,()->read(s));
	}
	@Test void boundsTextCountAndAgeAndClearsAcrossSessionChanges() throws Exception {
		var s=service();
		for (int n=0;n<80;n++) { udp(s,s.client.region,HudReadTest.ROOT,8,"[Proof] "+n+"x".repeat(600)); }
		var result=read(s); assertEquals(8,result.size());
		assertTrue(result.get(0).getAsJsonObject().get("text").getAsString().startsWith("[Proof] 72"));
		assertEquals(512,result.get(0).getAsJsonObject().get("text").getAsString().length());
		assertTrue(result.get(0).getAsJsonObject().get("truncated").getAsBoolean());
		s.now+=60_000_000_001L; assertEquals(0,read(s).size());
		udp(s,s.client.region,HudReadTest.ROOT,8,"[Proof] stale session");
		s.client.session=new LLUUID("99999999-9999-9999-9999-999999999999");
		assertEquals(0,read(s).size());
	}
}
