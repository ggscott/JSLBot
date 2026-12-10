package net.coagulate.JSLBot.Prims;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.regex.Pattern;

/** Firestorm's single-asset editable-source format; does not run a preprocessor. */
public final class FirestormScript {
	private static final int MAX_BYTES=1_000_000;
	private static final String MARKER="//start_unprocessed_text";
	private static final String START=MARKER+"\n/*",END="*/\n//end_unprocessed_text";
	private static final Pattern DIRECTIVE=Pattern.compile("(?m)^\\s*#\\s*(include|define)\\b");
	private static final Pattern ESCAPE=Pattern.compile("([/*])(?=[/*|])");
	private static final Pattern UNESCAPE=Pattern.compile("([/*])\\|");

	private FirestormScript() {}

	// Only exempt text physically inside the first, viewer-recognized block comment.
	private static int commentEnd(String asset) {
		if (!asset.startsWith(START)) {
			if (asset.startsWith(MARKER+"\n")||asset.startsWith(MARKER+"\r")) {
				throw new IllegalArgumentException("Invalid Firestorm source header (requires LF delimiters)");
			}
			return -1;
		}
		int close=asset.indexOf("*/",START.length());
		if (close<0||!asset.startsWith(END,close)||asset.indexOf(END)!=close) {
			throw new IllegalArgumentException("Invalid Firestorm editable-source comment");
		}
		int next=close+END.length();
		if (!asset.startsWith("\n",next)&&!asset.startsWith("\r\n",next)) {
			throw new IllegalArgumentException("Missing Firestorm end-marker line or expansion");
		}
		return close;
	}

	public static void validate(String asset) {
		if (asset.getBytes(StandardCharsets.UTF_8).length>MAX_BYTES) {
			throw new IllegalArgumentException("Script exceeds upload size limit");
		}
		int close=commentEnd(asset);
		String body=close<0?asset:asset.substring(close+END.length());
		if (body.isBlank()||DIRECTIVE.matcher(body).find()||
		    close>=0&&(asset.indexOf('\0')>=0||body.lines().allMatch(line->line.isBlank()||line.stripLeading().startsWith("//")))) {
			throw new IllegalArgumentException("Supply bounded, preprocessed LSL without #include/#define in the compiler body");
		}
	}

	/** Combine the exact build input with its expansion, or verify and retain native viewer output. */
	public static String pack(String original,String expanded) {
		if (original.isBlank()||original.indexOf('\0')>=0||original.startsWith("\uFEFF")||
		    original.getBytes(StandardCharsets.UTF_8).length>MAX_BYTES||commentEnd(original)>=0) {
			throw new IllegalArgumentException("Expected a bounded, unwrapped UTF-8 editor source without BOM");
		}
		if (expanded.startsWith("\uFEFF")) { throw new IllegalArgumentException("Expected UTF-8 expansion without BOM"); }
		validate(expanded);
		int close=commentEnd(expanded);
		if (close>=0) {
			String editable=UNESCAPE.matcher(expanded.substring(START.length(),close)).replaceAll("$1");
			if (!original.equals(editable)) { throw new IllegalArgumentException("Native asset contains a different editor source"); }
			return expanded;
		}
		String asset=START+ESCAPE.matcher(original).replaceAll("$1|")+END+"\n//nfo_preprocessor_version 0\n//mono\n\n"+expanded;
		validate(asset);
		return asset;
	}

	private static String read(Path path) throws IOException {
		try (var in=Files.newInputStream(path)) {
			byte[] bytes=in.readNBytes(MAX_BYTES+1);
			if (bytes.length>MAX_BYTES) { throw new IllegalArgumentException("Script exceeds upload size limit"); }
			return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
		}
	}

	/** Offline final build step. Never overwrite an input, an existing artifact or a reviewed file. */
	public static void main(String[] args) throws IOException {
		if (args.length!=3) { throw new IllegalArgumentException("Usage: FirestormScript <original> <expansion> <new-upload.lsl>"); }
		String asset=pack(read(Path.of(args[0])),read(Path.of(args[1])));
		Files.writeString(Path.of(args[2]),asset,StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
	}
}
