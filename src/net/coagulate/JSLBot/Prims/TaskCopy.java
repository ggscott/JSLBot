package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Packet;
import java.util.function.Consumer;

/** MoveTaskInventory has no operation reply. Only a matching destination readback establishes receipt. */
public final class TaskCopy {
	public interface Sender {
		void copy(String original,String folder) throws Exception;
		default void copy(String original,String folder,Consumer<Packet.Transmission> observer) throws Exception {
			copy(original,folder);
		}
	}
	/** Null transport fields mean the sender supplied no wire observations. */
	public record Outcome(String original,Boolean submitted,Boolean circuitAckObserved,
	                      boolean inventoryObserved,String inventoryItem,boolean outcomeUnknown) {}

	private final String original;
	private Packet.Transmission transmission;
	private String inventoryItem;

	TaskCopy(String original) { this.original=Reindex.id(original); }
	void send(Sender sender,String folder) throws Exception {
		sender.copy(original,folder,trace->transmission=trace);
	}
	void observed(String item) { inventoryItem=Reindex.id(item); }
	String inventoryItem() { return inventoryItem; }
	Outcome snapshot() {
		return new Outcome(original,transmission==null?null:transmission.submitted(),
			transmission==null?null:transmission.circuitAckObserved(),inventoryItem!=null,inventoryItem,inventoryItem==null);
	}
}
