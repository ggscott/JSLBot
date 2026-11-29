package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Auditor;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class AuditorXferTest {
	static class Bot extends HudReadTest.OfflineBot {
		final List<Message> sent=new ArrayList<>();
		Bot(Configuration config) { super(config); }
		@Override public void send(Message message,boolean reliable) { sent.add(message); }
	}
	record Fixture(Bot bot,Auditor auditor) {
		void active(boolean value) throws Exception {
			var field=Auditor.class.getDeclaredField("isAuditing"); field.setAccessible(true);
			((AtomicBoolean)field.get(auditor)).set(value);
		}
		void request() throws Exception {
			active(true); var object=bot.region.getObject(42); object.fullid=new LLUUID(HudReadTest.ROOT);
			var data=new ObjectUpdate_bObjectData(); data.vid=new U32(42);
			var update=new ObjectUpdate(); update.bobjectdata=List.of(data);
			auditor.objectUpdateUDPImmediate(new UDPEvent(bot,bot.region,update,"ObjectUpdate"));
			var method=Auditor.class.getDeclaredMethod("processInspectionQueue"); method.setAccessible(true); method.invoke(auditor);
		}
		void reply(String task) {
			var reply=new ReplyTaskInventory(); reply.binventorydata.vtaskid=new LLUUID(task);
			reply.binventorydata.vfilename=new Variable1("inventory.xml");
			auditor.replyTaskInventoryUDPImmediate(new UDPEvent(bot,bot.region,reply,"ReplyTaskInventory"));
		}
		void chunk(long id,int number,String text,Regional region) {
			var packet=new SendXferPacket(); packet.bxferid.vid.value=id; packet.bxferid.vpacket.value=number;
			packet.bdatapacket.vdata.value=text.getBytes(StandardCharsets.UTF_8);
			auditor.sendXferPacketUDPImmediate(new UDPEvent(bot,region,packet,"SendXferPacket"));
		}
	}
	Fixture fixture() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new Bot(config);
		return new Fixture(bot,new Auditor(bot,config));
	}
	@Test void inactiveAndActiveAuditorsIgnoreForeignRepliesAndLegacyXfersWithoutAcknowledgingOrParsing() throws Exception {
		var f=fixture(); PrintStream old=System.err; var errors=new ByteArrayOutputStream();
		try {
			System.setErr(new PrintStream(errors));
			f.reply(HudReadTest.ROOT); f.chunk(42,0x80000000,"inv_item 0\n{\n}",f.bot.region);
			assertTrue(f.bot.sent.isEmpty());
			f.request(); f.bot.sent.clear();
			f.reply(HudReadTest.OWNER); f.chunk(42,0x80000000,"inv_item 0\n{\n}",f.bot.region);
			assertTrue(f.bot.sent.isEmpty()); assertEquals("",errors.toString());
		} finally { System.setErr(old); }
	}
	@Test void onlyCorrelatedActiveAuditRequestRegistersAndAcknowledgesItsNonzeroXferId() throws Exception {
		var f=fixture(); f.request(); f.reply(HudReadTest.ROOT);
		var requests=f.bot.sent.stream().filter(p->p instanceof RequestXfer).map(p->(RequestXfer)p).toList();
		assertEquals(1,requests.size()); long id=requests.get(0).bxferid.vid.value; assertNotEquals(0,id);
		f.reply(HudReadTest.ROOT);
		assertEquals(1,f.bot.sent.stream().filter(p->p instanceof RequestXfer).count());
		f.bot.sent.clear();
		f.chunk(id==42?43:42,0x80000000,"inv_item 0\n{}",f.bot.region); assertTrue(f.bot.sent.isEmpty());
		f.chunk(id,0,"<llsd><map/></llsd>",f.bot.region);
		assertEquals(1,f.bot.sent.size()); assertInstanceOf(ConfirmXferPacket.class,f.bot.sent.get(0));
		f.chunk(id,0x80000001,"",f.bot.region);
		assertEquals(2,f.bot.sent.size());
		assertEquals(0x80000001,((ConfirmXferPacket)f.bot.sent.get(1)).bxferid.vpacket.value);
		f.chunk(id,0x80000001,"",f.bot.region); assertEquals(2,f.bot.sent.size(),"Completed xfers cannot be recreated");
	}
	@Test void ownedXferDoesNotAcknowledgeWrongRegionChangedSessionOrInactiveAudit() throws Exception {
		var f=fixture(); f.request(); f.reply(HudReadTest.ROOT);
		long id=f.bot.sent.stream().filter(p->p instanceof RequestXfer).map(p->(RequestXfer)p).findFirst().orElseThrow().bxferid.vid.value;
		f.bot.sent.clear();
		Regional other=new Circuit(f.bot,"127.0.0.1",0,2L,null).regional();
		f.chunk(id,0,"not XML",other); assertTrue(f.bot.sent.isEmpty());
		Regional original=f.bot.region; f.bot.region=other;
		f.chunk(id,0,"not XML",original); assertTrue(f.bot.sent.isEmpty());
		f.bot.region=original;
		LLUUID session=f.bot.session; f.bot.session=LLUUID.random();
		f.chunk(id,0,"not XML",f.bot.region); assertTrue(f.bot.sent.isEmpty());
		f.bot.session=session; f.active(false);
		f.chunk(id,0,"not XML",f.bot.region); assertTrue(f.bot.sent.isEmpty());
	}
}
