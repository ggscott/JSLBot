package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Inventory;
import net.coagulate.JSLBot.Packets.Types.LLUUID;
import net.coagulate.JSLBot.Prims.PrimPackets;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;

/** One reconciliation tied to the original login. The inventory reader never sends a rez. */
final class LoginAttachments {
	final Circuit circuit;
	private final JSLBot bot;
	private final Inventory inventory;
	private final LLUUID session,agent;
	private final long start=System.nanoTime(),deadline,quietNanos;
	private final Logger log;
	private CompletableFuture<Inventory.LoginAdds> pending;
	private volatile boolean closed;

	LoginAttachments(JSLBot bot,Inventory inventory,int quietMillis,int maxWaitMillis) {
		this.bot=bot; this.inventory=inventory; circuit=bot.circuit(); session=bot.getSession(); agent=bot.getUUID();
		quietNanos=TimeUnit.MILLISECONDS.toNanos(quietMillis); deadline=start+TimeUnit.MILLISECONDS.toNanos(maxWaitMillis);
		log=bot.getLogger("LoginAttachments");
	}
	private boolean current() {
		return !closed&&!bot.quitting()&&bot.isPrimary(circuit)&&circuit.botNullable()==bot&&
			session.equals(bot.getSession())&&agent.equals(bot.getUUID());
	}
	private void guardRead() {
		if (!current()||System.nanoTime()-deadline>=0) { throw new IllegalStateException("Login attachment read expired"); }
	}
	private void prepare() {
		var future=new CompletableFuture<Inventory.LoginAdds>(); pending=future;
		Thread reader=new Thread(()->{
			try {
				future.complete(inventory.prepareLoginAdds(new PrimPackets.Identity(agent.toUUIDString(),session.toUUIDString()),this::guardRead));
			} catch (IOException|RuntimeException e) { future.completeExceptionally(e); }
		},"Login COF metadata");
		reader.setDaemon(true); reader.start();
	}
	/** Null while waiting; otherwise the exact target IDs submitted, not a simulator acknowledgement. */
	Set<String> poll(long now) {
		if (!current()) { return skip("connection-changed"); }
		var tracker=circuit.regional().animations();
		boolean ready=circuit.handshakeComplete()&&tracker.attachmentsSettled(now,quietNanos);
		if (now-deadline>=0) {
			return skip(!ready?"attachment-set-not-settled":!inventory.downloadComplete()?"inventory-download-incomplete":"metadata-deadline");
		}
		if (!ready||!inventory.downloadComplete()||now-start<quietNanos) { return null; }
		if (pending==null) { prepare(); return null; }
		if (!pending.isDone()) { return null; }
		Inventory.LoginAdds plan;
		try { plan=pending.join(); }
		catch (CompletionException e) {
			Throwable cause=e.getCause();
			return skip("COF-read-failed ("+(cause instanceof IOException?cause.getMessage():cause.getClass().getSimpleName())+")");
		}
		Set<String> requested=new LinkedHashSet<>();
		List<String> skipped=new ArrayList<>(plan.skipped());
		int worn=0;
		synchronized(tracker) {
			if (!tracker.attachmentsSettled(now,quietNanos)) { return null; }
			Set<String> currentItems=tracker.wornItems();
			for (var add:plan.adds().entrySet()) {
				String id=add.getKey();
				if (currentItems.contains(id)) { worn++; continue; }
				if (!current()||System.nanoTime()-deadline>=0) { skipped.add(id+":expired"); continue; }
				try { circuit.send(add.getValue(),true); requested.add(id); }
				catch (IllegalStateException e) { skipped.add(id+":send-unconfirmed-no-retry"); }
			}
		}
		closed=true;
		log.info("Login COF add-only: candidates="+plan.adds().size()+", already-worn="+worn+
			", requested="+requested+", skipped="+skipped);
		return requested;
	}
	Set<String> skip(String reason) {
		closed=true;
		log.info("Login COF add-only: candidates=unknown, already-worn=unknown, requested=[], skipped="+reason);
		return Set.of();
	}
}
