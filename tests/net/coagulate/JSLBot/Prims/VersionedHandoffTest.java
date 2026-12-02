package net.coagulate.JSLBot.Prims;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class VersionedHandoffTest {
	private static final String ID="00000000-0000-0000-0000-000000000001";
	private static final String ROOT="00000000-0000-0000-0000-000000000002";
	private static final String REG="00000000-0000-0000-0000-000000000003";
	private static final String FOLDER="00000000-0000-0000-0000-000000000004";
	private static final String TARGET="00000000-0000-0000-0000-000000000005";
	private static final String ITEM="00000000-0000-0000-0000-000000000006";
	private static final String COPY_TX="00000000-0000-0000-0000-000000000007";
	private static final String OFFER_TX="00000000-0000-0000-0000-000000000008";
	private static VersionedHandoff.Plan plan(boolean execute,boolean copy,boolean send,String name,boolean rename,boolean runtime) {
		return new VersionedHandoff.Plan(ID,ROOT,REG,4,FOLDER,TARGET,0xe000,name,execute,copy,send,rename,runtime);
	}
	private static class Fake implements VersionedHandoff.Port {
		final List<VersionedHandoff.Receipt> journal=new ArrayList<>();
		long revision=4;
		int copies,offers,renames;
		boolean eligible=true,copyTimeout,copyReadbackFailure,offerTimeout,stale,staleAfterCopy;
		String binding="transaction";
		public void validate(long expected) {
			if (stale||expected!=revision) { throw new IllegalStateException("stale revision"); }
		}
		public long rename(String name,long expected) { validate(expected); renames++; return ++revision; }
		public VersionedHandoff.Copy copy(Consumer<String> before,BiConsumer<String,String> candidate) {
			before.accept(COPY_TX); copies++;
			assertEquals("copy-pending",journal.get(journal.size()-1).lastStage());
			if (copyTimeout) { throw new IllegalStateException("copy timeout"); }
			candidate.accept(ITEM,binding);
			if (copyReadbackFailure) { throw new IllegalStateException("original root readback failed"); }
			if (staleAfterCopy) { stale=true; }
			return new VersionedHandoff.Copy(ITEM,COPY_TX,binding,ROOT,FOLDER);
		}
		public VersionedHandoff.OfferCheck inspect(String item) {
			assertEquals(ITEM,item);
			var evidence=new com.google.gson.JsonObject(); evidence.addProperty("masks","observed");
			return new VersionedHandoff.OfferCheck(eligible,evidence);
		}
		public VersionedHandoff.Offer offer(String item,Consumer<String> before) {
			assertEquals(ITEM,item); before.accept(OFFER_TX); offers++;
			assertEquals("offer-pending",journal.get(journal.size()-1).lastStage());
			if (offerTimeout) { throw new IllegalStateException("offer acknowledgement lost"); }
			return new VersionedHandoff.Offer("offer-submitted-recipient-unverified",OFFER_TX,"submitted only");
		}
		public void journal(VersionedHandoff.Receipt receipt,boolean create) {
			if (create&&!journal.isEmpty()) { throw new IllegalStateException("journal already exists"); }
			journal.add(receipt);
		}
		public VersionedHandoff.Receipt previous() { return journal.isEmpty()?null:journal.get(journal.size()-1); }
	}
	@Test void successRecordsProvenancePermissionsAndSingleOffer() {
		var fake=new Fake();
		var receipt=VersionedHandoff.run(plan(true,true,true,null,false,false),fake);
		assertEquals("offer-submitted-recipient-unverified",receipt.status());
		assertEquals("offer-submitted",receipt.lastStage());
		assertEquals(4,receipt.baseRevision()); assertEquals(4,receipt.sourceRevision());
		assertEquals(ITEM,receipt.item()); assertEquals(COPY_TX,receipt.copyTransaction()); assertEquals(OFFER_TX,receipt.offerTransaction());
		assertEquals("transaction",receipt.binding()); assertEquals("observed",receipt.permissionEvidence().getAsJsonObject().get("masks").getAsString());
		assertTrue(receipt.evidenceLimit().contains("do not verify copied asset contents or recipient acceptance"));
		assertEquals(1,fake.copies); assertEquals(1,fake.offers); assertEquals(0,fake.renames);
	}
	@Test void previewAndMissingConfirmationsNeverActOrCreateJournal() {
		for (var p:List.of(plan(false,false,false,null,false,false),plan(true,false,true,null,false,false),
			plan(true,true,false,null,false,false),plan(true,true,true,"Version 5",false,true),
			plan(true,true,true,"Version 5",true,false))) {
			var fake=new Fake(); var result=VersionedHandoff.run(p,fake);
			assertTrue(List.of("preview","refused").contains(result.status()));
			assertTrue(fake.journal.isEmpty()); assertEquals(0,fake.copies+fake.offers+fake.renames);
		}
	}
	@Test void renameIsExplicitAndProducesNewSourceRevision() {
		var fake=new Fake();
		var receipt=VersionedHandoff.run(plan(true,true,true,"Version 5",true,true),fake);
		assertEquals("offer-submitted-recipient-unverified",receipt.status());
		assertEquals(4,receipt.baseRevision()); assertEquals(5,receipt.sourceRevision()); assertEquals(1,fake.renames);
		assertTrue(fake.journal.stream().anyMatch(r->r.lastStage().equals("rename-pending")));
	}
	@Test void staleRevisionAndPermissionFailureStopBeforeOffer() {
		var stale=new Fake(); stale.stale=true;
		var result=VersionedHandoff.run(plan(true,true,true,null,false,false),stale);
		assertEquals("failed",result.status()); assertEquals("prepared",result.lastStage());
		assertEquals(0,stale.copies+stale.offers);
		var denied=new Fake(); denied.eligible=false;
		result=VersionedHandoff.run(plan(true,true,true,null,false,false),denied);
		assertEquals("permissions-inspected",result.lastStage()); assertEquals(ITEM,result.item());
		assertEquals(1,denied.copies); assertEquals(0,denied.offers);
		var changed=new Fake(); changed.staleAfterCopy=true;
		result=VersionedHandoff.run(plan(true,true,true,null,false,false),changed);
		assertEquals("copy-observed",result.lastStage()); assertEquals(ITEM,result.item());
		assertEquals(1,changed.copies); assertEquals(0,changed.offers);
	}
	@Test void folderDeltaCannotAuthorizeOffer() {
		var fake=new Fake(); fake.binding="exclusive-folder-arrival";
		var result=VersionedHandoff.run(plan(true,true,true,null,false,false),fake);
		assertEquals("failed",result.status()); assertEquals("copy-observed",result.lastStage());
		assertEquals(ITEM,result.item()); assertEquals(COPY_TX,result.copyTransaction()); assertEquals(0,fake.offers);
		assertTrue(result.detail().contains("folder arrival alone"));
	}
	@Test void uncertainCopyOrOfferKeepsTransactionAndReplayNeverSendsAgain() {
		for (boolean copyTimeout:List.of(true,false)) {
			var fake=new Fake(); fake.copyTimeout=copyTimeout; fake.offerTimeout=!copyTimeout;
			var result=VersionedHandoff.run(plan(true,true,true,null,false,false),fake);
			assertEquals("failed",result.status()); assertEquals(COPY_TX,result.copyTransaction());
			assertEquals(copyTimeout?"copy-pending":"offer-pending",result.lastStage());
			if (!copyTimeout) { assertEquals(ITEM,result.item()); assertEquals(OFFER_TX,result.offerTransaction()); }
			var replay=VersionedHandoff.run(plan(true,true,true,null,false,false),fake);
			assertEquals("failed",replay.status()); assertTrue(replay.detail().contains("already journaled"));
			assertEquals(result.lastStage(),replay.lastStage()); assertEquals(result.copyTransaction(),replay.copyTransaction());
			assertEquals(result.item(),replay.item()); assertEquals(result.offerTransaction(),replay.offerTransaction());
			assertEquals(1,fake.copies); assertEquals(copyTimeout?0:1,fake.offers);
		}
	}
	@Test void copyItemIsRecordedBeforeOriginalRootReadback() {
		var fake=new Fake(); fake.copyReadbackFailure=true;
		var result=VersionedHandoff.run(plan(true,true,true,null,false,false),fake);
		assertEquals("failed",result.status()); assertEquals("copy-item-arrived",result.lastStage());
		assertEquals(ITEM,result.item()); assertEquals(COPY_TX,result.copyTransaction()); assertEquals(0,fake.offers);
	}
}
