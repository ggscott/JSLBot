package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Packets.Packet;
import net.coagulate.JSLBot.Packets.Messages.ChatFromViewer;
import net.coagulate.JSLBot.Packets.Types.*;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CircuitChatTest {
	private static void field(Circuit circuit,String name,Object value) throws Exception {
		var field=Circuit.class.getDeclaredField(name); field.setAccessible(true); field.set(circuit,value);
	}
	@Test void actualDatagramsHaveNoAckPaddingAndRetransmissionsClearTheAckFlag() throws Exception {
		var fixture=InventoryHandoffTest.fixture();
		try (DatagramSocket receiver=new DatagramSocket(0,InetAddress.getLoopbackAddress());
		     DatagramSocket sender=new DatagramSocket()) {
			receiver.setSoTimeout(2000);
			Circuit circuit=new Circuit(fixture.bot(),"127.0.0.1",receiver.getLocalPort(),1L,null);
			field(circuit,"socket",sender);
			field(circuit,"address",new InetSocketAddress(InetAddress.getLoopbackAddress(),receiver.getLocalPort()));
			ChatFromViewer message=new ChatFromViewer(fixture.bot());
			message.bchatdata.vchannel=new S32(-782190);
			String text="JSLPRIM|aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa|probe|abcdefab-1111-1111-1111-111111111111";
			message.bchatdata.vmessage=new Variable2(text);
			for (int speech:new int[]{1,2}) { for (boolean zeroCoded:new boolean[]{false,true}) {
				message.bchatdata.vtype=new U8(speech);
				var ackField=Circuit.class.getDeclaredField("ackqueue"); ackField.setAccessible(true);
				@SuppressWarnings("unchecked") List<Integer> acks=(List<Integer>)ackField.get(circuit);
				acks.add(0x12345678);
				Packet packet=new Packet(message); packet.setReliable(true); packet.setZeroCode(zeroCoded);
				circuit.send(packet);
				byte[] first=receive(receiver);
				Packet decoded=Packet.decode(ByteBuffer.wrap(first));
				assertNotNull(decoded); assertEquals(Set.of(0x12345678),decoded.appendedacks);
				assertEquals(-782190,((ChatFromViewer)decoded.message()).bchatdata.vchannel.value);
				assertEquals(speech,((ChatFromViewer)decoded.message()).bchatdata.vtype.value);
				assertEquals(message.bchatdata.vmessage.toString(),((ChatFromViewer)decoded.message()).bchatdata.vmessage.toString());
				assertEquals(1,first[first.length-1]);
				byte[] utf8=text.getBytes(StandardCharsets.UTF_8);
				ByteBuffer expected=ByteBuffer.allocate(10+32+2+utf8.length+1+1+4);
				expected.put((byte)(zeroCoded?0xd0:0x50)).putInt(packet.getSequence()).put((byte)0).putInt(0xffff0050);
				expected.put(HexFormat.of().parseHex(fixture.bot().getUUID().toUUIDString().replace("-","")));
				expected.put(HexFormat.of().parseHex(fixture.bot().getSession().toUUIDString().replace("-","")));
				expected.order(ByteOrder.LITTLE_ENDIAN).putShort((short)(utf8.length+1)).put(utf8).put((byte)0);
				expected.put((byte)speech).putInt(-782190);
				assertEquals(expected.capacity(),expected.position());
				byte[] body=zeroCoded?BotUtils.zeroEncode(expected.array()):expected.array();
				assertEquals(body.length+5,first.length);
				assertArrayEquals(body,Arrays.copyOf(first,body.length));
				circuit.send(packet);
				byte[] resent=receive(receiver);
				assertEquals(0,resent[0]&0x10);
				Packet retry=Packet.decode(ByteBuffer.wrap(resent));
				assertNotNull(retry); assertTrue(retry.appendedacks.isEmpty());
				assertEquals(message.bchatdata.vmessage.toString(),((ChatFromViewer)retry.message()).bchatdata.vmessage.toString());
			} }
		}
	}
	private static byte[] receive(DatagramSocket receiver) throws Exception {
		DatagramPacket datagram=new DatagramPacket(new byte[4096],4096); receiver.receive(datagram);
		return Arrays.copyOf(datagram.getData(),datagram.getLength());
	}
}
