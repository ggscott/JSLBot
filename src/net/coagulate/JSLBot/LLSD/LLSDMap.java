package net.coagulate.JSLBot.LLSD;

import org.w3c.dom.NodeList;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * A Map container in LLSD.
 *
 * @author Iain Price
 */
public class LLSDMap extends Container {
	private final Map<String,Atomic> data=new HashMap<>();
	private final Set<String> undefinedKeys=new HashSet<>();
	private final Set<String> invalidUuidKeys=new HashSet<>();
	private boolean validStructure=true;
	
	/**
	 * Create an LLSD Map from a list of XML nodes.
	 *
	 * @param nodes NodeList contents of this map
	 */
	public LLSDMap(@Nonnull final NodeList nodes) {
		Set<String> seen=new HashSet<>();
		for (int i=0;i<nodes.getLength();i+=2) {
			if (!"key".equals(nodes.item(i).getNodeName())||i+1>=nodes.getLength()) { validStructure=false; }
			final String key=nodes.item(i).getFirstChild().getNodeValue();
			if (!seen.add(key)) { validStructure=false; }
			if (nodes.item(i+1)!=null&&"uuid".equals(nodes.item(i+1).getNodeName())&&
			    !nodes.item(i+1).getTextContent().matches("(?i)([0-9a-f]{32}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})")) {
				invalidUuidKeys.add(key);
			}
			@Nullable final Atomic a=Atomic.create(nodes.item(i+1));
			if (a!=null) {
				data.put(key,a);
			} else { undefinedKeys.add(key); }
		}
	}
	
	public LLSDMap() {
	}
	
	
	// ---------- INSTANCE ----------
	@Nonnull
	@Override
	public String toXML(final String lineprefix) {
		@Nonnull final StringBuilder resp=new StringBuilder(lineprefix+"<map>\n");
		for (@Nonnull final Map.Entry<String,Atomic> entry: data.entrySet()) {
			resp.append(lineprefix).append("<key>").append(entry.getKey()).append("</key>\n");
			resp.append(entry.getValue().toXML(lineprefix+"  "));
		}
		resp.append(lineprefix).append("</map>\n");
		return resp.toString();
	}
	
	@Nonnull
	public Set<String> keys() {
		return data.keySet();
	}
	
	public boolean containsKey(final String key) {
		return data.containsKey(key);
	}

	public boolean hasUndefinedKey(final String key) { return undefinedKeys.contains(key); }
	public boolean hasInvalidUuidKey(final String key) { return invalidUuidKeys.contains(key); }
	public boolean hasValidStructure() { return validStructure; }
	
	public Atomic get(final String key) {
		return data.get(key);
	}

	public LLSDMap singleBlock(String key) throws IOException {
		if (get(key) instanceof LLSDMap block) { return block; }
		if (get(key) instanceof LLSDArray blocks&&blocks.get().size()==1&&blocks.get().get(0) instanceof LLSDMap block) { return block; }
		throw new IOException("EventQueue block unavailable/ambiguous: "+key);
	}
	
	/**
	 * Get a key, with a default value if not present.
	 *
	 * @param key Key to get
	 * @param def Default atomic to return
	 * @return The atomic from the map, or the default if not present.
	 */
	public Atomic get(final String key,final Atomic def) {
		return data.getOrDefault(key,def);
	}
	
	public void put(final String ack,final Atomic atom) {
		data.put(ack,atom);
	}
}
