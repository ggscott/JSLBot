package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Packets.Packet;
import net.coagulate.JSLBot.Packets.Messages.ChatFromViewer;
import net.coagulate.JSLBot.Packets.Messages.PacketAck;
import net.coagulate.JSLBot.Packets.Messages.PacketAck_bPackets;
import net.coagulate.JSLBot.Packets.Messages.ScriptDialogReply;
import net.coagulate.JSLBot.Prims.PrimPackets;
import net.coagulate.JSLBot.Packets.Types.*;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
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
			message.bchatdata.vchannel=new S32(12345);
			String text="JSLPRIM|aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa|probe|abcdefab-1111-1111-1111-111111111111";
			message.bchatdata.vmessage=new Variable2(text);
			for (int speech:new int[]{1,2}) { for (boolean zeroCoded:new boolean[]{false,true}) {
				message.bchatdata.vtype=new U8(speech);
				var ackField=Circuit.class.getDeclaredField("ackqueue"); ackField.setAccessible(true);
				@SuppressWarnings("unchecked") List<Integer> acks=(List<Integer>)ackField.get(circuit);
				acks.add(0x12345678);
				Packet packet=new Packet(message); packet.setReliable(true); packet.setZeroCode(zeroCoded);
				Packet.Transmission trace=packet.trackTransmission();
				circuit.send(packet);
				byte[] first=receive(receiver);
				Packet decoded=Packet.decode(ByteBuffer.wrap(first));
				assertNotNull(decoded); assertEquals(Set.of(0x12345678),decoded.appendedacks);
				assertEquals(12345,((ChatFromViewer)decoded.message()).bchatdata.vchannel.value);
				assertEquals(speech,((ChatFromViewer)decoded.message()).bchatdata.vtype.value);
				assertEquals(message.bchatdata.vmessage.toString(),((ChatFromViewer)decoded.message()).bchatdata.vmessage.toString());
				assertEquals(1,first[first.length-1]);
				byte[] utf8=text.getBytes(StandardCharsets.UTF_8);
				ByteBuffer expected=ByteBuffer.allocate(10+32+2+utf8.length+1+1+4);
				expected.put((byte)(zeroCoded?0xd0:0x50)).putInt(packet.getSequence()).put((byte)0).putInt(0xffff0050);
				expected.put(HexFormat.of().parseHex(fixture.bot().getUUID().toUUIDString().replace("-","")));
				expected.put(HexFormat.of().parseHex(fixture.bot().getSession().toUUIDString().replace("-","")));
				expected.order(ByteOrder.LITTLE_ENDIAN).putShort((short)(utf8.length+1)).put(utf8).put((byte)0);
				expected.put((byte)speech).putInt(12345);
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
				assertTrue(trace.describe().contains("attempts=2, socketSuccesses=2, socketFailures=0"));
				assertTrue(trace.describe().contains("wireAckCount=0"));
				assertTrue(trace.describe().contains(zeroCoded?"wireMessageId=unknown":"wireMessageId=0xffff0050"));
			} }
		}
	}
	private static byte[] receive(DatagramSocket receiver) throws Exception {
		DatagramPacket datagram=new DatagramPacket(new byte[4096],4096); receiver.receive(datagram);
		return Arrays.copyOf(datagram.getData(),datagram.getLength());
	}
	@Test void unsignedAckTrailerIsExcludedFromZerocodingAndLimitedToTheDatagram() {
		ByteBuffer data=ByteBuffer.allocate(2048).put((byte)0x90).putInt(7).put((byte)0);
		data.putInt(0xfffffffb).put((byte)0).put((byte)1); // PacketAck, zero blocks
		for (int i=0;i<255;i++) { data.putInt(0x12340000+i); }
		Packet packet=Packet.decode(data.put((byte)255).flip());
		assertTrue(((PacketAck)packet.message()).bpackets.isEmpty());
		assertEquals(255,packet.appendedacks.size());
		assertTrue(packet.appendedacks.contains(0x123400fe));
	}
	@Test void standaloneAckCountIsUnsignedAndMissingIdsAreNotSubstituted() {
		ByteBuffer data=ByteBuffer.allocate(11+255*4).put((byte)0).putInt(7).put((byte)0);
		data.putInt(0xfffffffb).put((byte)255).order(ByteOrder.LITTLE_ENDIAN);
		for (int i=0;i<255;i++) { data.putInt(0x12340000+i); }
		PacketAck ack=assertInstanceOf(PacketAck.class,Packet.decode(data.flip()).message());
		assertEquals(255,ack.bpackets.size()); assertEquals(0x123400fe,ack.bpackets.get(254).vid.value);
		data.rewind().limit(data.limit()-1);
		assertThrows(BufferUnderflowException.class,()->Packet.decode(data));
	}
	@Test void unknownReliableMessagesAreAckedAndValidTrailersSurviveUndecodableBodies() throws Exception {
		var f=InventoryHandoffTest.fixture();
		Circuit circuit=new Circuit(f.bot(),"127.0.0.1",12345,1L,null);
		var ackField=Circuit.class.getDeclaredField("ackqueue"); ackField.setAccessible(true);
		for (int mode=0;mode<3;mode++) {
			Packet sent=new Packet(new PacketAck()); sent.setReliable(true);
			((PacketAck)sent.message()).bpackets=List.of();
			var trace=sent.trackTransmission();
			ByteBuffer bytes=ByteBuffer.allocate(sent.size()); sent.write(circuit,bytes);
			trace.attempted(bytes.array(),bytes.position(),0,"loopback");
			ByteBuffer data=ByteBuffer.allocate(32).put((byte)0x50).putInt(77+mode).put((byte)0);
			if (mode==1) { data.put((byte)0xff); } // truncated message ID
			else { data.putInt(0xffff7ffe); }
			assertNull(circuit.receivePacket(data.putInt(sent.getSequence()).put((byte)(mode==2?2:1)).flip()));
			assertTrue(trace.describe().contains("circuitAckObserved="+(mode!=2)));
			assertEquals(List.of(77),ackField.get(circuit));
		}
	}
	@Test void productionMessageSendObservesWireSocketAndOnlyTheMatchingAckWithoutPayloads() throws Exception {
		var fixture=InventoryHandoffTest.fixture();
		try (DatagramSocket receiver=new DatagramSocket(0,InetAddress.getLoopbackAddress());
		     DatagramSocket sender=new DatagramSocket()) {
			receiver.setSoTimeout(2000);
			Circuit circuit=new Circuit(fixture.bot(),"127.0.0.1",receiver.getLocalPort(),1L,null);
			field(circuit,"socket",sender);
			field(circuit,"address",new InetSocketAddress(InetAddress.getLoopbackAddress(),receiver.getLocalPort()));
			String token="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
			String text="JSLPRIM|"+token+"|probe|abcdefab-1111-1111-1111-111111111111";
			ScriptDialogReply message=PrimPackets.helperRequest(new PrimPackets.Identity(
				fixture.bot().getUUID().toUUIDString(),fixture.bot().getSession().toUUIDString()),text);
			var observed=new AtomicReference<Packet.Transmission>();
			circuit.send(message,true,observed::set);
			byte[] datagram=receive(receiver);
			Packet decoded=Packet.decode(ByteBuffer.wrap(datagram));
			String status=observed.get().describe();
			assertTrue(status.contains("attempts=1, socketSuccesses=1, socketFailures=0"));
			assertTrue(status.contains("wireBytes="+datagram.length+", serializedBytes="+datagram.length));
			assertTrue(status.contains("sequence="+Integer.toUnsignedString(decoded.getSequence())));
			assertTrue(status.contains("wireMessageId=0xffff00bf")); assertTrue(status.contains("flags=0x40"));
			byte[] agent=HexFormat.of().parseHex(fixture.bot().getUUID().toUUIDString().replace("-",""));
			byte[] session=HexFormat.of().parseHex(fixture.bot().getSession().toUUIDString().replace("-",""));
			byte[] utf8=text.getBytes(StandardCharsets.UTF_8);
			ByteBuffer expected=ByteBuffer.allocate(10+32+16+4+4+1+utf8.length+1);
			expected.put((byte)0x40).putInt(decoded.getSequence()).put((byte)0).putInt(0xffff00bf);
			expected.put(agent).put(session).put(agent);
			expected.order(ByteOrder.LITTLE_ENDIAN).putInt(-782190).putInt(0).put((byte)(utf8.length+1)).put(utf8).put((byte)0);
			assertArrayEquals(expected.array(),datagram);
			assertEquals(text,((ScriptDialogReply)decoded.message()).bdata.vbuttonlabel.toString());
			assertTrue(status.contains("circuitAckObserved=false"));
			assertFalse(status.contains(token)); assertFalse(status.contains("JSLPRIM"));
			assertFalse(status.contains(fixture.bot().getSession().toUUIDString()));
			var ack=Circuit.class.getDeclaredMethod("receivedAck",int.class); ack.setAccessible(true);
			ack.invoke(circuit,decoded.getSequence()+1);
			assertTrue(observed.get().describe().contains("circuitAckObserved=false"));
			PacketAck reply=new PacketAck(); PacketAck_bPackets block=new PacketAck_bPackets();
			block.vid=new U32(decoded.getSequence()); reply.bpackets=new ArrayList<>(); reply.bpackets.add(block);
			var process=Circuit.class.getDeclaredMethod("processPacket",Packet.class); process.setAccessible(true);
			process.invoke(circuit,new Packet(reply));
			assertTrue(observed.get().describe().contains("circuitAckObserved=true"));
			assertTrue(observed.get().describe().contains("do not prove chat dispatch"));
		}
	}
	@Test void failedSocketSendIsNotReportedAsSuccessfulSubmission() throws Exception {
		var fixture=InventoryHandoffTest.fixture();
		try (DatagramSocket sender=new DatagramSocket()) {
			Circuit circuit=new Circuit(fixture.bot(),"127.0.0.1",12345,1L,null);
			field(circuit,"socket",sender); field(circuit,"address",new InetSocketAddress("127.0.0.1",12345));
			sender.close();
			ChatFromViewer message=new ChatFromViewer(fixture.bot());
			message.bchatdata.vmessage=new Variable2("private request");
			var observed=new AtomicReference<Packet.Transmission>();
			// Legacy Circuit.send logs the first two failures instead of throwing; the trace must not hide them.
			circuit.send(message,true,observed::set);
			String status=observed.get().describe();
			assertTrue(status.contains("socketSuccesses=0, socketFailures=1"));
			assertTrue(status.contains("lastFailure=SocketException"));
			assertTrue(status.contains("circuitAckObserved=false")); assertFalse(status.contains("private request"));
		}
	}
}
