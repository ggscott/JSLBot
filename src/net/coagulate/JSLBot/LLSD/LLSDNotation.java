package net.coagulate.JSLBot.LLSD;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;

/** Notation values used by the viewer's generic inventory dispatcher. Lengths count bytes, not characters. */
public final class LLSDNotation {
	private final byte[] data;
	private int pos;

	private LLSDNotation(byte[] data) { this.data=data; }

	public static LLSDMap parseMap(byte[] bytes) throws IOException {
		if (bytes.length>65535) { throw new IOException("Oversized generic inventory parameter"); }
		LLSDNotation parser=new LLSDNotation(bytes);
		try {
			parser.space();
			if (parser.take("<?")) {
				parser.space(); parser.expect("llsd/notation"); parser.space(); parser.expect("?>");
			}
			Atomic value=parser.value(0);
			parser.space();
			parser.take("\0");
			if (!(value instanceof LLSDMap map)||parser.pos!=bytes.length) { throw parser.invalid(); }
			return map;
		} catch (IllegalArgumentException e) {
			throw parser.invalid();
		}
	}
	private IOException invalid() { return new IOException("Invalid inventory LLSD notation at byte "+pos); }
	private void space() {
		while (pos<data.length&&Character.isWhitespace(data[pos])) { pos++; }
	}
	private boolean take(String token) {
		if (pos+token.length()>data.length) { return false; }
		for (int i=0;i<token.length();i++) { if (data[pos+i]!=token.charAt(i)) { return false; } }
		pos+=token.length();
		return true;
	}
	private void expect(String token) throws IOException {
		if (!take(token)) { throw invalid(); }
	}
	private Atomic value(int depth) throws IOException {
		space();
		if (depth>16||pos>=data.length) { throw invalid(); }
		if (take("{")) {
			LLSDMap map=new LLSDMap(); space();
			if (!take("}")) {
				do {
					space(); String key=quoted(); space(); expect(":");
					if (map.containsKey(key)) { throw invalid(); }
					map.put(key,value(depth+1)); space();
				} while (take(","));
				expect("}");
			}
			return map;
		}
		if (take("[")) {
			LLSDArray array=new LLSDArray(); space();
			if (!take("]")) {
				do { array.add(value(depth+1)); space(); } while (take(","));
				expect("]");
			}
			return array;
		}
		if (take("i")) { return new LLSDInteger(number()); }
		if (take("u")) {
			if (pos+36>data.length) { throw invalid(); }
			String id=new String(data,pos,36,StandardCharsets.US_ASCII); pos+=36;
			if (!java.util.UUID.fromString(id).toString().equalsIgnoreCase(id)) { throw invalid(); }
			return new LLSDUUID(id);
		}
		if (take("true")||take("1")) { return new LLSDBoolean(true); }
		if (take("false")||take("0")) { return new LLSDBoolean(false); }
		if (take("b64")) { return new LLSDBinary(quoted()); }
		if (take("b16")) { return binary(HexFormat.of().parseHex(quoted())); }
		if (take("b(")) { return binary(sized()); }
		if (take("s(")) { return new LLSDString(utf8(sized())); }
		return new LLSDString(quoted());
	}
	private static LLSDBinary binary(byte[] bytes) {
		return new LLSDBinary(Base64.getEncoder().encodeToString(bytes));
	}
	private int number() {
		int start=pos;
		take("-");
		while (pos<data.length&&data[pos]>='0'&&data[pos]<='9') { pos++; }
		return Integer.parseInt(new String(data,start,pos-start,StandardCharsets.US_ASCII));
	}
	private byte[] sized() throws IOException {
		int size=number(); expect(")\"");
		if (size<0||size>=data.length-pos) { throw invalid(); }
		byte[] bytes=java.util.Arrays.copyOfRange(data,pos,pos+size);
		pos+=size; expect("\"");
		return bytes;
	}
	private static String utf8(byte[] bytes) throws IOException {
		return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
	}
	private String quoted() throws IOException {
		if (pos>=data.length||(data[pos]!='\''&&data[pos]!='"')) { throw invalid(); }
		byte delimiter=data[pos++];
		ByteArrayOutputStream text=new ByteArrayOutputStream();
		while (pos<data.length) {
			byte c=data[pos++];
			if (c==delimiter) { return utf8(text.toByteArray()); }
			if (c!='\\') { text.write(c); continue; }
			if (pos==data.length) { throw invalid(); }
			text.write(switch (data[pos++]) {
				case '\\','\'','"' -> data[pos-1];
				case 'n' -> '\n'; case 'r' -> '\r'; case 't' -> '\t'; case 'b' -> '\b';
				case 'a' -> 7; case 'v' -> 11; case 'f' -> '\f';
				case 'x' -> {
					if (pos+2>data.length) { throw invalid(); }
					int hex=HexFormat.fromHexDigits(new String(data,pos,2,StandardCharsets.US_ASCII));
					pos+=2; yield hex;
				}
				default -> throw invalid();
			});
		}
		throw invalid();
	}
}
