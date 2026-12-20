package net.coagulate.JSLBot.Render;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Bounded reader for binary LLSD as used by mesh asset headers and LOD blocks; never executes or fetches anything. */
public final class BinaryLlsd {
	private static final int MAX_DEPTH=16,MAX_ITEMS=1_000_000;
	private final ByteBuffer in;
	private int items;
	private BinaryLlsd(ByteBuffer in) { this.in=in; }

	/** The first value of a binary LLSD document and the offset just past it. */
	public record Parsed(Object value,int end) {}

	public static Parsed parse(byte[] data,int offset) {
		if (offset<0||offset>data.length) { throw new IllegalArgumentException("LLSD offset outside data"); }
		ByteBuffer buffer=ByteBuffer.wrap(data); buffer.position(offset);
		BinaryLlsd reader=new BinaryLlsd(buffer);
		try {
			Object value=reader.value(0);
			return new Parsed(value,buffer.position());
		} catch (java.nio.BufferUnderflowException e) { throw new IllegalArgumentException("Truncated binary LLSD",e); }
	}
	private Object value(int depth) {
		if (depth>MAX_DEPTH) { throw new IllegalArgumentException("Binary LLSD nesting exceeds limit"); }
		if (++items>MAX_ITEMS) { throw new IllegalArgumentException("Binary LLSD item count exceeds limit"); }
		int type=in.get()&255;
		switch (type) {
			case '!': return null;
			case '1': return Boolean.TRUE;
			case '0': return Boolean.FALSE;
			case 'i': return (long)in.getInt();
			case 'r': case 'd': return in.getDouble();
			case 'u': { byte[] raw=new byte[16]; in.get(raw); return raw; }
			case 'b': return bytes(length());
			case 's': case 'l': return new String(bytes(length()),StandardCharsets.UTF_8);
			case '{': {
				int count=length(); Map<String,Object> map=new LinkedHashMap<>();
				for (int i=0;i<count;i++) {
					if (in.get()!='k') { throw new IllegalArgumentException("Binary LLSD map key expected"); }
					String key=new String(bytes(length()),StandardCharsets.UTF_8);
					if (map.containsKey(key)) { throw new IllegalArgumentException("Duplicate binary LLSD key "+key); }
					map.put(key,value(depth+1));
				}
				if (in.get()!='}') { throw new IllegalArgumentException("Binary LLSD map terminator expected"); }
				return map;
			}
			case '[': {
				int count=length(); List<Object> list=new ArrayList<>();
				for (int i=0;i<count;i++) { list.add(value(depth+1)); }
				if (in.get()!=']') { throw new IllegalArgumentException("Binary LLSD array terminator expected"); }
				return list;
			}
			default: throw new IllegalArgumentException("Unsupported binary LLSD type 0x"+Integer.toHexString(type));
		}
	}
	private int length() {
		int length=in.getInt();
		if (length<0||length>in.remaining()) { throw new IllegalArgumentException("Binary LLSD length exceeds data"); }
		return length;
	}
	private byte[] bytes(int length) { byte[] raw=new byte[length]; in.get(raw); return raw; }

	/** Offset after an optional legacy "&lt;? LLSD/Binary ?&gt;" line and its newline. */
	public static int skipNotationHeader(byte[] data) {
		byte[] marker="<? LLSD/Binary ?>".getBytes(StandardCharsets.US_ASCII);
		if (data.length<=marker.length) { return 0; }
		for (int i=0;i<marker.length;i++) { if (data[i]!=marker[i]) { return 0; } }
		return marker.length+(data[marker.length]=='\n'?1:0);
	}
}
