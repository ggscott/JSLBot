package net.coagulate.JSLBot.Prims;

import com.google.gson.JsonElement;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** One-shot, journaled orchestration; the port owns all live inventory safeguards. */
public final class VersionedHandoff {
	private VersionedHandoff() {}

	public record Plan(String id,String root,String registrationId,long baseRevision,String folder,String recipient,
	                   int expectedBits,String rename,boolean execute,boolean confirmCopy,boolean confirmSend,
	                   boolean confirmRename,boolean confirmRuntime) {
		public Plan {
			id=Layout.uuid(id); root=Layout.uuid(root); registrationId=Layout.uuid(registrationId);
			folder=Layout.uuid(folder); recipient=Layout.uuid(recipient);
			if (baseRevision<0||expectedBits==0||(expectedBits&~0xe000)!=0) {
				throw new IllegalArgumentException("Invalid revision or expected permission bits");
			}
			if (rename!=null&&rename.isBlank()) { throw new IllegalArgumentException("Explicit rename must not be blank"); }
		}
	}
	public record Copy(String item,String transaction,String binding,String original,String folder) {}
	public record OfferCheck(boolean eligible,JsonElement evidence) {}
	public record Offer(String status,String transaction,String evidence) {}
	public record Receipt(int schemaVersion,String handoffId,String root,String registrationId,long baseRevision,
	                      long sourceRevision,String folder,String recipient,int expectedBits,String requestedName,
	                      String status,String lastStage,String item,String copyTransaction,
	                      String binding,String offerTransaction,JsonElement permissionEvidence,String detail,String evidenceLimit) {}
	public interface Port {
		void validate(long revision);
		long rename(String name,long revision);
		Copy copy(Consumer<String> beforeSubmit,BiConsumer<String,String> candidate) throws Exception;
		OfferCheck inspect(String item) throws Exception;
		Offer offer(String item,Consumer<String> beforeSubmit) throws Exception;
		void journal(Receipt receipt,boolean create);
		Receipt previous();
	}
	private static final String LIMIT="Source revision provenance and transaction-correlated copy do not verify copied asset contents or recipient acceptance. Scripts may override prim properties.";
	private static final class State {
		final Plan plan;
		long revision;
		String stage="prepared",item,copyTransaction,binding,offerTransaction;
		JsonElement permissionEvidence;
		State(Plan plan) { this.plan=plan; revision=plan.baseRevision(); }
		Receipt receipt(String status,String detail) {
			return new Receipt(1,plan.id(),plan.root(),plan.registrationId(),plan.baseRevision(),revision,plan.folder(),
				plan.recipient(),plan.expectedBits(),plan.rename(),status,stage,
				item,copyTransaction,binding,offerTransaction,permissionEvidence,detail,LIMIT);
		}
		void persist(Port port,String stage) {
			this.stage=stage; port.journal(receipt("in-progress",null),false);
		}
	}
	public static Receipt run(Plan plan,Port port) {
		Objects.requireNonNull(plan); Objects.requireNonNull(port);
		State state=new State(plan);
		if (!plan.execute()) { return state.receipt("preview","No live action or journal created; explicit confirmations required for execution."); }
		if (!plan.confirmCopy()||!plan.confirmSend()||
		    plan.rename()!=null&&(!plan.confirmRename()||!plan.confirmRuntime())) {
			return state.receipt("refused","Explicit copy and send confirmations, and rename/runtime confirmations when renaming, are required.");
		}
		boolean created=false;
		try {
			port.journal(state.receipt("in-progress",null),true); created=true;
			port.validate(state.revision);
			if (plan.rename()!=null) {
				state.persist(port,"rename-pending");
				state.revision=port.rename(plan.rename(),state.revision);
				state.persist(port,"rename-verified");
				port.validate(state.revision);
			}
			Copy copy=port.copy(tx->{
				if (state.copyTransaction!=null) { throw new IllegalStateException("Multiple copy submissions prohibited"); }
				state.copyTransaction=Layout.uuid(tx); state.persist(port,"copy-pending");
			},(item,binding)->{
				state.item=Layout.uuid(item); state.binding=binding; state.persist(port,"copy-item-arrived");
			});
			if (state.item==null||!state.item.equals(Layout.uuid(copy.item()))||!Objects.equals(state.binding,copy.binding())) {
				throw new IllegalStateException("Copy item evidence changed after arrival");
			}
			if (state.copyTransaction==null||!state.copyTransaction.equals(Layout.uuid(copy.transaction()))) {
				throw new IllegalStateException("Copy transaction does not match the journaled submission");
			}
			state.persist(port,"copy-observed");
			if (!plan.root().equals(Layout.uuid(copy.original()))||!plan.folder().equals(Layout.uuid(copy.folder()))||
			    !"transaction".equals(copy.binding())) {
				throw new IllegalStateException("Copy lacks transaction correlation; folder arrival alone cannot prove provenance");
			}
			port.validate(state.revision);
			OfferCheck check=port.inspect(state.item); state.permissionEvidence=check.evidence();
			state.persist(port,"permissions-inspected");
			if (!check.eligible()) { throw new IllegalStateException("Current inventory permissions do not permit the checked offer"); }
			Offer offer=port.offer(state.item,tx->{
				if (state.offerTransaction!=null) { throw new IllegalStateException("Multiple offers prohibited"); }
				state.offerTransaction=Layout.uuid(tx); state.persist(port,"offer-pending");
			});
			if (!"offer-submitted-recipient-unverified".equals(offer.status())||state.offerTransaction==null||
			    !state.offerTransaction.equals(Layout.uuid(offer.transaction()))) {
				throw new IllegalStateException("Offer not confirmed submitted: "+offer.evidence());
			}
			state.persist(port,"offer-submitted");
			Receipt done=state.receipt("offer-submitted-recipient-unverified",offer.evidence());
			port.journal(done,false); return done;
		} catch (Exception failure) {
			Receipt result=state.receipt("failed",failure.getMessage());
			if (!created) {
				try {
					Receipt previous=port.previous();
					if (previous!=null) {
						return new Receipt(previous.schemaVersion(),previous.handoffId(),previous.root(),previous.registrationId(),
							previous.baseRevision(),previous.sourceRevision(),previous.folder(),previous.recipient(),previous.expectedBits(),
							previous.requestedName(),"failed",previous.lastStage(),previous.item(),
							previous.copyTransaction(),previous.binding(),previous.offerTransaction(),previous.permissionEvidence(),
							"Handoff ID already journaled; no action retried. Last receipt: "+previous.status()+"; "+previous.detail(),LIMIT);
					}
				} catch (RuntimeException readFailure) {
					return state.receipt("failed",failure.getMessage()+"; existing journal unreadable; never retry: "+readFailure.getMessage());
				}
			}
			if (created) {
				try { port.journal(result,false); }
				catch (RuntimeException journalFailure) {
					result=state.receipt("failed",failure.getMessage()+"; failure receipt could not be journaled: "+journalFailure.getMessage());
				}
			}
			return result;
		}
	}
}
