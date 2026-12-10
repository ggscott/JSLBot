package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.ObjectData;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.LLUUID;

import java.util.*;

/** The simulator's signalled playbacks for our avatar on one circuit. */
public final class SeatAnimations {
	private static final LLUUID NULL_ID=new LLUUID();
	// Common posture animations from the viewer's llanimationstates.cpp.
	private static final Map<LLUUID,String> POSTURES=Map.ofEntries(
		Map.entry(new LLUUID("1a5fe8ac-a804-8a5d-7cbd-56bd83184568"),"sit"),
		Map.entry(new LLUUID("b1709c8d-ecd3-54a1-4f28-d55ac0840782"),"sit_female"),
		Map.entry(new LLUUID("1c7600d6-661f-b87b-efe2-d7421eb93c86"),"sit_ground"),
		Map.entry(new LLUUID("a8dee56f-2eae-9e7a-05a2-6fb92b97e21e"),"sit_to_stand"),
		Map.entry(new LLUUID("2408fe9e-df1d-1d7d-f4ff-1384fa7b350f"),"stand"),
		Map.entry(new LLUUID("3da1d753-028a-5446-24f3-9c9b856d9422"),"standup"),
		Map.entry(new LLUUID("15468e00-3400-bb66-cecc-646d7c14458e"),"stand_1"),
		Map.entry(new LLUUID("370f3a20-6ca6-9971-848c-9a01bc42ae3c"),"stand_2"),
		Map.entry(new LLUUID("42b46214-4b44-79ae-deb8-0df61424ff4b"),"stand_3"),
		Map.entry(new LLUUID("f22fed8b-a5ed-2c93-64d5-bdd8b93c889f"),"stand_4"));

	private record Playback(LLUUID id,int sequence) {}
	private final Regional region;
	private Map<Playback,Set<LLUUID>> playing=new LinkedHashMap<>();
	private final Set<Playback> stopRequested=new HashSet<>();
	private Integer parent;
	private boolean received;

	SeatAnimations(Regional region) { this.region=region; }

	public synchronized void update(AvatarAnimation snapshot) {
		if (!snapshot.bsender.vid.equals(region.circuit().bot().getUUID())) { return; }
		Map<Playback,Set<LLUUID>> next=new LinkedHashMap<>();
		for (int i=0;i<snapshot.banimationlist.size();i++) {
			var animation=snapshot.banimationlist.get(i);
			Playback key=new Playback(animation.vanimid,animation.vanimsequenceid.value);
			Set<LLUUID> sources=next.computeIfAbsent(key,k->new LinkedHashSet<>(playing.getOrDefault(k,Set.of())));
			if (i<snapshot.banimationsourcelist.size()) {
				LLUUID source=snapshot.banimationsourcelist.get(i).vobjectid;
				if (!source.equals(NULL_ID)) { sources.add(source); }
			}
		}
		playing=next;
		stopRequested.retainAll(next.keySet());
		received=true;
	}

	public synchronized String describe() {
		if (!received) { return "No AvatarAnimation received for this avatar in this region yet."; }
		StringBuilder text=new StringBuilder("Signalled animations: ").append(playing.size());
		playing.forEach((key,sources)->{
			text.append('\n').append(key.id.toUUIDString());
			String label=POSTURES.get(key.id);
			if (label!=null) { text.append(" (").append(label).append(')'); }
			text.append(" seq=").append(key.sequence).append(" source=");
			StringJoiner names=new StringJoiner(", ");
			for (LLUUID id:sources) {
				ObjectData source=region.getObject(id);
				names.add(id.toUUIDString()+(source!=null&&source.name!=null?" ("+source.name+")":""));
			}
			text.append(sources.isEmpty()?"not reported":names);
		});
		return text.toString();
	}

	public synchronized void observeParent(int newParent) {
		if (parent==null||newParent!=parent) {
			stopSeatAnimations();
			parent=newParent;
			stopRequested.clear();
		}
	}

	public synchronized boolean hasOwnAvatar() { return parent!=null; }

	public synchronized void beforeObjectsRemoved(List<KillObject_bObjectData> removed) {
		if (parent==null||parent==0) { return; }
		int seatRoot=root(region.findObject(parent));
		if (removed.stream().anyMatch(obj->obj.vid.value==parent||(seatRoot!=0&&obj.vid.value==seatRoot))) {
			// The sources are still resolvable here, before the linkset's local IDs disappear or get reused.
			observeParent(0);
		}
	}

	public synchronized void stopSeatAnimations() {
		if (parent==null||parent==0||playing.isEmpty()) { return; }
		JSLBot bot=region.circuit().bot();
		if (!bot.isPrimary(region.circuit())) { return; }
		int seatRoot=root(region.findObject(parent));
		if (seatRoot==0) { return; }
		// AgentAnimation can stop an asset ID, not an individual source or sequence.
		Set<LLUUID> seat=new LinkedHashSet<>(),other=new HashSet<>();
		playing.forEach((key,sources)->{
			if (sources.isEmpty()||sources.stream().anyMatch(id->root(region.getObject(id))!=seatRoot)) {
				other.add(key.id);
			} else if (!stopRequested.contains(key)) { seat.add(key.id); }
		});
		seat.removeAll(other);
		seat.remove(NULL_ID); // A null AnimID is the viewer's animation-state reset.
		for (LLUUID id:seat) {
			AgentAnimation stop=new AgentAnimation(bot);
			var animation=new AgentAnimation_bAnimationList();
			animation.vanimid=id;
			animation.vstartanim.value=0;
			stop.banimationlist=List.of(animation);
			stop.bphysicalavatareventlist=List.of(new AgentAnimation_bPhysicalAvatarEventList());
			region.circuit().send(stop,true);
			playing.keySet().stream().filter(key->key.id.equals(id)).forEach(stopRequested::add);
		}
	}

	private int root(ObjectData object) {
		Set<Integer> visited=new HashSet<>();
		while (object!=null&&!object.agent&&object.fullid!=null&&object.parentid!=null&&visited.add(object.id.value)) {
			if (object.parentid.value==0) { return object.id.value; }
			object=region.findObject(object.parentid.value);
		}
		return 0; // Unknown ancestry, cycle, or an attachment parented through an avatar.
	}
}
