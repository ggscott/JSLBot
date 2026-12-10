package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Packet;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Handlers.Inventory;
import net.coagulate.JSLBot.Prims.InventoryHandoff;
import net.coagulate.JSLBot.Prims.PrimPackets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.logging.*;
import static org.junit.jupiter.api.Assertions.*;

class SeatTest {
	private static final LLUUID STAND=new LLUUID("2408fe9e-df1d-1d7d-f4ff-1384fa7b350f");
	private final LLUUID chair=LLUUID.random(),cushion=LLUUID.random(),attachment=LLUUID.random();
	private final List<Packet> sent=new ArrayList<>();
	private HudReadTest.OfflineBot bot;
	private Circuit circuit;
	private Inventory loginInventory;
	private DatagramSocket socket;

	@BeforeEach void setup() throws Exception {
		LLCATruster.doNotUse();
		// Exercise the real encoder, reliability flags and decoder without sending any traffic.
		socket=new DatagramSocket((SocketAddress)null) {
			@Override public void send(DatagramPacket p) {
				Packet decoded=Packet.decode(ByteBuffer.wrap(Arrays.copyOfRange(p.getData(),p.getOffset(),p.getOffset()+p.getLength())));
				sent.add(Objects.requireNonNull(decoded));
			}
		};
		configure(HudReadTest.config());
	}

	private void configure(Configuration config) throws Exception {
		config.put("handlers","CnC,Objects,Agent");
		config.put("homeseat",chair.toUUIDString());
		bot=new HudReadTest.OfflineBot(config) {
			@Override public Handler getHandler(String name) {
				return name.equals("Inventory")&&loginInventory!=null?loginInventory:super.getHandler(name);
			}
		};
		circuit=bot.region.circuit();
		bot.setPrimaryCircuit(circuit);
		bot.brain().prepare();
		var sock=Circuit.class.getDeclaredField("socket"); sock.setAccessible(true); sock.set(circuit,socket);
		var addr=Circuit.class.getDeclaredField("address"); addr.setAccessible(true);
		addr.set(circuit,new InetSocketAddress(InetAddress.getLoopbackAddress(),12345));
	}

	@AfterEach void close() { socket.close(); }

	private void event(Message message) { new UDPEvent(bot,bot.region,message,message.getName()).submit(); }
	private String command(String name) {
		return new CommandEvent(bot,bot.region,name,Map.of(),null).execute();
	}
	private void object(int local,LLUUID uuid,int parent,boolean avatar) {
		object(local,uuid,parent,avatar,null);
	}
	private void object(int local,LLUUID uuid,int parent,boolean avatar,String item) {
		bot.region.getObject(local).requested=true;
		var block=new ObjectUpdate_bObjectData();
		block.vid=new U32(local); block.vfullid=uuid; block.vparentid=new U32(parent);
		block.vpcode=new U8(avatar?47:9); block.vobjectdata.value=new byte[avatar?76:60];
		if (item!=null) { block.vnamevalue=new Variable2("AttachItemID STRING RW SV "+item); }
		ObjectUpdate update=new ObjectUpdate(); update.bobjectdata=List.of(block); event(update);
	}
	private void poseSnapshot(LLUUID sender,List<LLUUID> ids,List<LLUUID> sources,int sequence) {
		AvatarAnimation msg=new AvatarAnimation();
		msg.bsender.vid=sender; msg.banimationlist=new ArrayList<>(); msg.banimationsourcelist=new ArrayList<>();
		for (LLUUID id:ids) {
			var animation=new AvatarAnimation_bAnimationList(); animation.vanimid=id;
			animation.vanimsequenceid=new S32(sequence); msg.banimationlist.add(animation);
		}
		for (LLUUID id:sources) {
			var source=new AvatarAnimation_bAnimationSourceList(); source.vobjectid=id; msg.banimationsourcelist.add(source);
		}
		event(msg);
	}
	private void handshake() throws Exception {
		var method=Circuit.class.getDeclaredMethod("processPacket",Packet.class); method.setAccessible(true);
		method.invoke(circuit,new Packet(new RegionHandshake()));
		assertTrue(circuit.handshakeComplete());
		sent.clear();
	}
	private void later() { poll(System.nanoTime(),31000); }
	private void poll(long start,int millis) { bot.dispatchDeferredActions(start+TimeUnit.MILLISECONDS.toNanos(millis)); }
	private LLUUID stopped(Packet packet) {
		assertTrue(packet.getReliable());
		var stop=assertInstanceOf(AgentAnimation.class,packet.message());
		assertEquals(bot.getUUID(),stop.bagentdata.vagentid); assertEquals(bot.getSession(),stop.bagentdata.vsessionid);
		assertEquals(1,stop.banimationlist.size()); assertEquals(0,stop.banimationlist.get(0).vstartanim.value);
		assertEquals(1,stop.bphysicalavatareventlist.size()); assertEquals(0,stop.bphysicalavatareventlist.get(0).vtypedata.value.length);
		return stop.banimationlist.get(0).vanimid;
	}

	private java.util.concurrent.CountDownLatch loginPlan() {
		var read=new java.util.concurrent.CountDownLatch(1);
		loginInventory=new Inventory(bot,HudReadTest.config()) {
			@Override public boolean downloadComplete() { return true; }
			@Override public LoginAdds prepareLoginAdds(PrimPackets.Identity identity,Runnable guard) {
				guard.run();
				var item=InventoryHandoffTest.item(HudReadTest.WEARER,0);
				var adds=new LoginAdds(Map.of(item.id(),InventoryHandoff.loginAdd(identity,item)),List.of());
				read.countDown(); return adds;
			}
		};
		return read;
	}
	private void pollUntilSent(long now) throws InterruptedException {
		long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
		while (sent.isEmpty()&&System.nanoTime()<end) { bot.dispatchDeferredActions(now); Thread.sleep(2); }
		assertFalse(sent.isEmpty());
	}
	@Test void loginAddPrecedesSitAndStartsAFreshQuietWindowOnlyAfterTheRequestedRootArrives() throws Exception {
		var read=loginPlan(); bot.beginLoginAttachments(); bot.deferHomeSeat();
		handshake(); object(2,bot.getUUID(),0,true); object(4,attachment,2,false); // Unmapped temporary root.
		poseSnapshot(bot.getUUID(),List.of(STAND),List.of(),3);
		long start=System.nanoTime(); poll(start,4700);
		assertEquals(1,read.getCount()); assertTrue(sent.isEmpty());
		poll(start,5100); assertTrue(read.await(3,TimeUnit.SECONDS));
		pollUntilSent(start+TimeUnit.MILLISECONDS.toNanos(5200));
		assertEquals(1,sent.size()); assertTrue(sent.get(0).getReliable());
		var add=assertInstanceOf(RezMultipleAttachmentsFromInv.class,sent.get(0).message());
		assertEquals(0,add.bheaderdata.vfirstdetachall.value); assertEquals(0x80,add.bobjectdata.get(0).vattachmentpt.value&255);
		assertEquals(new LLUUID(InventoryHandoffTest.ITEM),add.bobjectdata.get(0).vitemid);
		poll(start,13000); assertEquals(1,sent.size(),"No early sit before the requested target is observed");
		object(5,LLUUID.random(),2,false,InventoryHandoffTest.ITEM);
		poll(start,14000); poll(start,18999); assertEquals(1,sent.size());
		poll(start,19000); later(); assertEquals(2,sent.size()); assertInstanceOf(AgentRequestSit.class,sent.get(1).message());
	}
	@Test void lateServerRezWinsBeforeSendAndOptOutRunsNoInventoryRead() throws Exception {
		var read=loginPlan(); bot.beginLoginAttachments(); bot.deferHomeSeat();
		handshake(); object(2,bot.getUUID(),0,true); poseSnapshot(bot.getUUID(),List.of(),List.of(),0);
		long start=System.nanoTime(); poll(start,5100); assertTrue(read.await(3,TimeUnit.SECONDS));
		object(4,attachment,2,false,InventoryHandoffTest.ITEM);
		poll(start,5300); pollUntilSent(start+TimeUnit.MILLISECONDS.toNanos(11000));
		assertEquals(1,sent.size()); assertInstanceOf(AgentRequestSit.class,sent.get(0).message());
		var cfg=HudReadTest.config(); cfg.put("reconcileLoginAttachments","false"); configure(cfg);
		read=loginPlan(); bot.beginLoginAttachments(); handshake(); object(2,bot.getUUID(),0,true);
		poll(System.nanoTime(),6000); later(); assertEquals(1,read.getCount()); assertTrue(sent.isEmpty());
	}

	@Test void loginWithoutSeatCanAddButNeverUsesAnExpiredOrDepartedCircuit() throws Exception {
		var read=loginPlan(); bot.beginLoginAttachments(); handshake(); object(2,bot.getUUID(),0,true);
		long now=System.nanoTime(); poll(now,5100); assertTrue(read.await(3,TimeUnit.SECONDS));
		bot.setPrimaryCircuit(new Circuit(bot,"127.0.0.1",0,2L,null)); bot.setPrimaryCircuit(circuit);
		poll(now,6000); assertTrue(sent.isEmpty());
		read=loginPlan(); bot.beginLoginAttachments(); now=System.nanoTime(); poll(now,5100); assertTrue(read.await(3,TimeUnit.SECONDS));
		poll(now,31000); assertTrue(sent.isEmpty());
		read=loginPlan(); bot.beginLoginAttachments(); now=System.nanoTime(); poll(now,5100); assertTrue(read.await(3,TimeUnit.SECONDS));
		pollUntilSent(now+TimeUnit.MILLISECONDS.toNanos(5200)); later();
		assertEquals(1,sent.size()); assertInstanceOf(RezMultipleAttachmentsFromInv.class,sent.get(0).message());
	}

	@Test void standStopsOnlyUnambiguousSeatSourcesAndDoesNotInventAnimationState() {
		object(10,chair,0,false); object(11,cushion,10,false);
		object(12,LLUUID.random(),10,false); object(20,bot.getUUID(),12,true); object(30,attachment,20,false);
		bot.region.getObject(10).name="Meeting chair";
		LLUUID rootPose=LLUUID.random(),childPose=LLUUID.random(),shared=LLUUID.random(),ao=LLUUID.random();
		List<LLUUID> motions=List.of(rootPose,childPose,ao,shared,shared,STAND);
		poseSnapshot(LLUUID.random(),motions,List.of(chair),1);
		assertTrue(command("animations").startsWith("No AvatarAnimation"));
		poseSnapshot(bot.getUUID(),motions,List.of(chair,cushion,attachment,chair,attachment),7);
		String before=command("animations");
		assertTrue(before.contains(rootPose.toUUIDString()+" seq=7 source="+chair.toUUIDString()+" (Meeting chair)"));
		assertTrue(before.contains(STAND.toUUIDString()+" (stand) seq=7 source=not reported"));
		assertTrue(sent.isEmpty());
		bot.controlflags=0x2000;
		command("stand");
		assertEquals(0x12000,assertInstanceOf(AgentUpdate.class,sent.get(0).message()).bagentdata.vcontrolflags.value);
		assertEquals(0x2000,bot.controlflags);
		assertEquals(3,sent.size());
		assertEquals(Set.of(rootPose,childPose),Set.of(stopped(sent.get(1)),stopped(sent.get(2))));
		assertEquals(before,command("animations")); // Report the simulator, not what we requested.
		object(20,bot.getUUID(),0,true);
		assertEquals(3,sent.size());
		poseSnapshot(bot.getUUID(),List.of(STAND),List.of(),8);
		assertEquals("Signalled animations: 1\n"+STAND.toUUIDString()+" (stand) seq=8 source=not reported",command("animations"));
	}

	@Test void observedUnparentStopsCurrentPlaybackEvenIfLatestPacketOmitsItsSource() {
		object(1,chair,0,false); object(2,bot.getUUID(),1,true);
		LLUUID pose=LLUUID.random(),previous=LLUUID.random();
		poseSnapshot(bot.getUUID(),List.of(previous,pose),List.of(chair,chair),1);
		poseSnapshot(bot.getUUID(),List.of(pose),List.of(),1);
		object(2,bot.getUUID(),0,true);
		assertEquals(1,sent.size()); assertEquals(pose,stopped(sent.get(0)));
		object(2,bot.getUUID(),1,true);
		poseSnapshot(bot.getUUID(),List.of(pose),List.of(),2); // Different playback with no attribution.
		object(2,bot.getUUID(),0,true);
		assertEquals(1,sent.size());
		poseSnapshot(bot.getUUID(),List.of(),List.of(),2);
		assertEquals("Signalled animations: 0",command("animations"));
	}

	@Test void homeSeatWaitsForHandshakeEvenIfAvatarArrivedFirstThenSendsOneReliableZeroOffsetRequest() throws Exception {
		assertTrue(bot.deferHomeSeat());
		object(4,attachment,2,false); // Sent before its wearer.
		object(2,bot.getUUID(),0,true);
		poseSnapshot(bot.getUUID(),List.of(STAND),List.of(),3);
		bot.dispatchDeferredActions(System.nanoTime());
		assertTrue(sent.isEmpty());
		handshake(); long start=System.nanoTime(); poll(start,0);
		object(4,attachment,2,false); // Duplicate update.
		poseSnapshot(bot.getUUID(),List.of(STAND),List.of(),3);
		poseSnapshot(LLUUID.random(),List.of(LLUUID.random()),List.of(),8);
		object(5,LLUUID.random(),0,true); object(6,LLUUID.random(),5,false); // Another wearer's root.
		poll(start,4999); assertTrue(sent.isEmpty());
		poll(start,5000); later();
		assertEquals(1,sent.size()); assertTrue(sent.get(0).getReliable()); assertTrue(sent.get(0).getZeroCode());
		var sit=assertInstanceOf(AgentRequestSit.class,sent.get(0).message());
		assertEquals(chair,sit.btargetobject.vtargetid);
		assertEquals("<0.0,0.0,0.0>",sit.btargetobject.voffset.toString());
	}

	@Test void playbackRestartAndAttachmentChurnEachRestartTheQuietWindow() throws Exception {
		handshake(); object(2,bot.getUUID(),0,true); object(4,attachment,2,false);
		poseSnapshot(bot.getUUID(),List.of(STAND),List.of(),3);
		assertTrue(bot.deferHomeSeat());
		long start=System.nanoTime(); poll(start,0);
		poseSnapshot(bot.getUUID(),List.of(STAND),List.of(),4);
		poll(start,4800); poll(start,5100); assertTrue(sent.isEmpty());
		// Even a detach/reattach between polls that restores the identical set is activity.
		var removed=new KillObject(); var root=new KillObject_bObjectData(); root.vid=new U32(4);
		removed.bobjectdata=List.of(root); event(removed); object(4,attachment,2,false);
		poll(start,9600); poll(start,11000); assertTrue(sent.isEmpty());
		object(7,LLUUID.random(),4,false); // An attachment child, not another worn root.
		poll(start,14599); assertTrue(sent.isEmpty());
		poll(start,14600); assertEquals(1,sent.size()); assertInstanceOf(AgentRequestSit.class,sent.get(0).message());
	}

	@Test void configuredDeadlineBoundsContinuousChurnAndMissingAttachmentEvidence() throws Exception {
		Configuration config=HudReadTest.config();
		config.put("homeSeatQuietMillis","125"); config.put("homeSeatMaxWaitMillis","1000"); configure(config);
		handshake(); object(2,bot.getUUID(),0,true);
		object(4,attachment,2,false); bot.deferHomeSeat();
		long start=System.nanoTime(); poll(start,0); poll(start,200); assertTrue(sent.isEmpty()); // No self snapshot yet.
		poseSnapshot(bot.getUUID(),List.of(),List.of(),0);
		poll(start,210); poll(start,334); assertTrue(sent.isEmpty());
		poll(start,335); assertEquals(1,sent.size()); sent.clear();

		bot.deferHomeSeat(); start=System.nanoTime();
		for (int i=0;i<1000;i+=100) {
			poseSnapshot(bot.getUUID(),List.of(STAND),List.of(),i); poll(start,i);
			assertTrue(sent.isEmpty());
		}
		poll(start,1000); later(); assertEquals(1,sent.size()); sent.clear();
		object(4,attachment,0,false); // Detached, and no new attachment has been observed.
		bot.deferHomeSeat(); start=System.nanoTime(); poll(start,0); poll(start,500);
		assertTrue(sent.isEmpty()); poll(start,1000); later(); assertEquals(1,sent.size());
	}

	@Test void removingTheSeatStopsItsChildPoseBeforeTheLocalIdsAreReused() {
		object(10,chair,0,false); object(11,cushion,10,false); object(2,bot.getUUID(),11,true);
		LLUUID pose=LLUUID.random();
		poseSnapshot(bot.getUUID(),List.of(pose),List.of(cushion),3);
		var removed=new KillObject();
		var child=new KillObject_bObjectData(); child.vid=new U32(11);
		var root=new KillObject_bObjectData(); root.vid=new U32(10);
		removed.bobjectdata=List.of(child,root); event(removed);
		assertEquals(1,sent.size()); assertEquals(pose,stopped(sent.get(0)));
		LLUUID unrelated=LLUUID.random();
		object(11,unrelated,0,false);
		poseSnapshot(bot.getUUID(),List.of(LLUUID.random()),List.of(unrelated),4);
		object(2,bot.getUUID(),0,true);
		assertEquals(1,sent.size());
	}

	@Test void homeSeatTimeoutFallsBackOnlyOnTheOriginalHandshakenCircuit() throws Exception {
		bot.deferHomeSeat(); poll(System.nanoTime(),15000); handshake(); later();
		assertTrue(sent.isEmpty()); // Expired without a handshake, no delayed retry.
		bot.deferHomeSeat(); poll(System.nanoTime(),16000);
		assertTrue(sent.isEmpty()); // Handshake alone doesn't trigger an early sit.
		later(); later();
		assertEquals(1,sent.size()); assertInstanceOf(AgentRequestSit.class,sent.get(0).message());
		bot.deferHomeSeat(); bot.setPrimaryCircuit(new Circuit(bot,"127.0.0.1",0,2L,null)); later();
		bot.setPrimaryCircuit(circuit); later(); assertEquals(1,sent.size());
		bot.deferHomeSeat(); command("stand"); later();
		assertEquals(2,sent.size()); assertInstanceOf(AgentUpdate.class,sent.get(1).message());
	}

	@Test void sitResponseRecordsTheReportedTransformAndStillCompletesTheSit() {
		var response=new AvatarSitResponse(); response.bsitobject.vid=cushion;
		response.bsittransform.vsitposition=new LLVector3(1,2,3);
		response.bsittransform.vsitrotation.x=0.25f; response.bsittransform.vautopilot.value=1;
		Logger log=bot.getLogger("Handler.Agent"); Level previous=log.getLevel();
		List<String> messages=new ArrayList<>();
		java.util.logging.Handler capture=new java.util.logging.Handler() {
			public void publish(LogRecord record) { messages.add(record.getMessage()); }
			public void flush() {}
			public void close() {}
		};
		log.setLevel(Level.INFO); log.addHandler(capture);
		try { event(response); } finally { log.removeHandler(capture); log.setLevel(previous); }
		assertTrue(messages.contains("AvatarSitResponse: SitObject="+cushion.toUUIDString()+
			" SitPosition=<1.0,2.0,3.0> SitRotation=<0.25,0.0,0.0> AutoPilot=true"));
		assertEquals(1,sent.size()); assertInstanceOf(AgentSit.class,sent.get(0).message());
	}
}
