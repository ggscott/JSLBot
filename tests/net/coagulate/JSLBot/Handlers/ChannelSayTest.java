package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.Packets.Messages.ChatFromViewer;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ChannelSayTest {
	private static CommandEvent event(InventoryCopyTest.Bot bot,boolean local) {
		var event=new CommandEvent(bot,bot.region,"channelSay",Map.of(),null);
		event.localConsole(local); return event;
	}
	@Test void localConsoleSendsNormalSayOnExactChannelWithUtf8Payload() throws Exception {
		var fixture=InventoryCopyTest.fixture();
		var bot=fixture.bot(); var cnc=new CnC(bot,new TransientConfiguration());
		String text="status caf\u00e9";
		assertEquals("0 - Sent",cnc.channelSayCommand(event(bot,true),"7421",text));
		var sent=assertInstanceOf(ChatFromViewer.class,bot.sent);
		assertEquals(7421,sent.bchatdata.vchannel.value);
		assertEquals(1,sent.bchatdata.vtype.value);
		byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
		assertArrayEquals(Arrays.copyOf(bytes,bytes.length+1),sent.bchatdata.vmessage.value);
		assertEquals(bot.getUUID(),sent.bagentdata.vagentid);
		assertEquals(bot.getSession(),sent.bagentdata.vsessionid);
	}
	@Test void remoteInvocationAndInvalidInputSendNothing() throws Exception {
		var fixture=InventoryCopyTest.fixture(); var bot=fixture.bot();
		var cnc=new CnC(bot,new TransientConfiguration());
		assertThrows(IllegalArgumentException.class,()->cnc.channelSayCommand(event(bot,false),"7421","status"));
		for (String channel:new String[]{null,"","zero","0","-1","2147483648"}) {
			assertThrows(IllegalArgumentException.class,()->cnc.channelSayCommand(event(bot,true),channel,"status"));
		}
		for (String text:new String[]{null,""," ","bad\0text","x".repeat(1024),"\u00e9".repeat(512)}) {
			assertThrows(IllegalArgumentException.class,()->cnc.channelSayCommand(event(bot,true),"7421",text));
		}
		assertNull(bot.sent);
	}
	@Test void acceptsMaximumChannelAndByteBoundaryWithoutChangingLegacyCommands() throws Exception {
		var fixture=InventoryCopyTest.fixture(); var bot=fixture.bot();
		var cnc=new CnC(bot,new TransientConfiguration()); var event=event(bot,true);
		cnc.channelSayCommand(event,"2147483647","x".repeat(1023));
		assertEquals(Integer.MAX_VALUE,((ChatFromViewer)bot.sent).bchatdata.vchannel.value);
		assertEquals(1024,((ChatFromViewer)bot.sent).bchatdata.vmessage.value.length);
		cnc.sayCommand(event,"status"); assertLegacy(bot,1);
		cnc.shoutCommand(event,"status"); assertLegacy(bot,2);
		cnc.whisperCommand(event,"status"); assertLegacy(bot,0);
	}
	private static void assertLegacy(InventoryCopyTest.Bot bot,int type) {
		var sent=assertInstanceOf(ChatFromViewer.class,bot.sent);
		assertEquals(0,sent.bchatdata.vchannel.value);
		assertEquals(type,sent.bchatdata.vtype.value);
		assertEquals("status",sent.bchatdata.vmessage.toString());
	}
}
