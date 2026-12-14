package net.coagulate.JSLBot.Prims;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deliberately limited local HUD preprocessor. It never exposes source or
 * preprocessor diagnostics to callers.
 */
public final class HudScriptBuild {
	private static final int LIMIT=1_000_000;
	private static final Pattern DIRECTIVE=Pattern.compile("^\\s*#\\s*(\\w+)\\b(.*)$");
	private static final Pattern NAME=Pattern.compile("[A-Za-z_][A-Za-z_0-9]*");
	private static final Pattern INCLUDE=Pattern.compile("\\s*\"([^\"\\r\\n]+)\"\\s*");
	private static final Pattern DEFINE=Pattern.compile("\\s*([A-Za-z_][A-Za-z_0-9]*)(.*)");
	private static final Pattern KEY=Pattern.compile("\"([^\"\\\\]*)\"");
	private final Path root;
	private final Map<String,String> macros=new HashMap<>();
	private final Map<String,String> includes=new TreeMap<>();
	private final Set<Path> stack=new HashSet<>();
	private boolean keyFromConfig;
	private String configKey;
	private boolean keyUsed;
	private final StringBuilder output=new StringBuilder();

	public record Receipt(String script,Map<String,String> includes,String sourceSha256,String result) {}
	@FunctionalInterface public interface Upload { boolean upload(Path source) throws IOException; }

	private HudScriptBuild(Path root) throws IOException {
		this.root=root.toRealPath();
		if (!Files.isDirectory(this.root)) { throw new IOException("Invalid include root"); }
	}

	public static Receipt run(Path root,String script,boolean execute,Upload upload) throws IOException {
		try {
			HudScriptBuild build=new HudScriptBuild(root);
			build.read(script,0);
			build.validate();
			String source=build.output.toString();
			Receipt preview=new Receipt(script,Map.copyOf(build.includes),hash(source.getBytes(StandardCharsets.UTF_8)),
				"expanded; simulator compilation not checked");
			if (!execute) { return preview; }
			if (upload==null) { throw new IOException("Upload unavailable"); }
			boolean readback=withPrivateFile(build.root,source,upload);
			return new Receipt(script,preview.includes(),preview.sourceSha256(),readback?
				"compiled; stopped; asset read back":"compiled; stopped; asset readback unavailable");
		} catch (BuildFailure failure) {
			throw new IOException("HUD build refused: "+failure.reason);
		} catch (IOException|RuntimeException failure) {
			throw new IOException("HUD build failed; source and diagnostics suppressed; upload outcome and running state may be unknown; inspect target before retrying");
		}
	}

	private static final class BuildFailure extends IOException {
		final String reason;
		BuildFailure(String reason) { super(reason); this.reason=reason; }
	}
	private static void fail(String reason) throws BuildFailure { throw new BuildFailure(reason); }
	private record Conditional(boolean parent,boolean condition,boolean otherwise) {
		boolean active() { return parent&&(otherwise?!condition:condition); }
	}

	private void read(String name,int depth) throws IOException {
		if (depth>32||name.indexOf('\0')>=0) { fail("include nesting limit"); }
		Path relative=Path.of(name);
		if (relative.isAbsolute()||relative.normalize().startsWith("..")) { fail("include outside root"); }
		Path path;
		try { path=root.resolve(relative).toRealPath(); }
		catch (IOException e) { fail("missing or unreadable include"); return; }
		if (!path.startsWith(root)||!Files.isRegularFile(path)) { fail("include outside root"); }
		if (!stack.add(path)) { fail("recursive include"); }
		try {
			byte[] bytes=Files.readAllBytes(path);
			if (bytes.length>LIMIT) { fail("input too large"); }
			includes.put(root.relativize(path).toString().replace('\\','/'),hash(bytes));
			String text=stripComments(new String(bytes,StandardCharsets.UTF_8));
			Deque<Conditional> conditions=new ArrayDeque<>();
			for (String line:text.split("\\R",-1)) {
				if (line.endsWith("\\")) { fail("continued lines unsupported"); }
				Matcher directive=DIRECTIVE.matcher(line);
				boolean active=conditions.isEmpty()||conditions.peek().active();
				if (!directive.matches()) {
					if (active) { output.append(expand(line,new HashSet<>())).append('\n'); }
					if (output.length()>LIMIT) { fail("expanded source too large"); }
					continue;
				}
				String kind=directive.group(1),arg=directive.group(2).trim();
				switch (kind) {
					case "ifdef", "ifndef" -> {
						if (!NAME.matcher(arg).matches()) { fail("unsupported conditional"); }
						boolean present=macros.containsKey(arg);
						conditions.push(new Conditional(active,kind.equals("ifdef")?present:!present,false));
					}
					case "else" -> {
						if (!arg.isEmpty()||conditions.isEmpty()||conditions.peek().otherwise()) { fail("invalid conditional"); }
						Conditional c=conditions.pop(); conditions.push(new Conditional(c.parent(),c.condition(),true));
					}
					case "endif" -> {
						if (!arg.isEmpty()||conditions.isEmpty()) { fail("invalid conditional"); }
						conditions.pop();
					}
					case "include" -> {
						if (!active) { break; }
						Matcher m=INCLUDE.matcher(arg);
						if (!m.matches()) { fail("unsupported include"); }
						read(m.group(1),depth+1);
					}
					case "define" -> {
						if (!active) { break; }
						Matcher m=DEFINE.matcher(arg);
						if (!m.matches()||m.group(2).startsWith("(")) { fail("unsupported macro"); }
						String macro=m.group(1),value=m.group(2).trim();
						if (macro.equals("DEBUG_JSON")) { fail("DEBUG_JSON is active"); }
						if (macro.equals("USE_LAZY_LISTS")||macro.equals("USE_SWITCHES")) { fail("Firestorm syntax extension unsupported"); }
						if (maskStrings(value).contains("#")) { fail("macro stringification and token pasting unsupported"); }
						if (macro.equals("COMMS_DEVKEY")) {
							if (!path.equals(root.resolve("configuration.lsl").toRealPath())) { fail("developer key must come from configuration"); }
							validateKey(value);
							keyFromConfig=true; configKey=value;
						}
						macros.put(macro,value);
					}
					default -> fail("unsupported preprocessor directive");
				}
			}
			if (!conditions.isEmpty()) { fail("unterminated conditional"); }
		} finally { stack.remove(path); }
	}

	private void validate() throws IOException {
		if (!keyFromConfig||!Objects.equals(configKey,macros.get("COMMS_DEVKEY"))||!keyUsed) {
			fail("developer key include missing or unused");
		}
		validateKey(configKey);
		if (macros.containsKey("DEBUG_JSON")) { fail("DEBUG_JSON is active"); }
		String source=output.toString();
		if (source.getBytes(StandardCharsets.UTF_8).length>LIMIT) { fail("expanded source too large"); }
		String code=maskStrings(source);
		if (Pattern.compile("\\bswitch\\s*\\(|\\b(?!return\\b)[A-Za-z_][A-Za-z_0-9]*\\s*\\[").matcher(code).find()) {
			fail("Firestorm syntax extension unsupported");
		}
	}
	private static String maskStrings(String text) {
		return text.replaceAll("\"(?:\\\\.|[^\"\\\\])*\"","\"\"");
	}

	private static void validateKey(String value) throws IOException {
		Matcher m=KEY.matcher(value);
		if (!m.matches()) { fail("developer key must be a nonempty string literal"); }
		String key=m.group(1).trim().toLowerCase(Locale.ROOT);
		if (key.isEmpty()||key.matches("[x0-]+")||key.contains("placeholder")||key.contains("your")||
		    key.contains("changeme")||key.contains("replace")||key.contains("example")||key.contains("sample")||
		    key.contains("insert")||key.contains("dummy")||key.equals("todo")||key.equals("null")) {
			fail("invalid developer authorization");
		}
	}

	private String expand(String line,Set<String> visiting) throws IOException {
		StringBuilder result=new StringBuilder();
		for (int i=0;i<line.length();) {
			char c=line.charAt(i);
			if (c=='"') {
				int start=i++;
				while (i<line.length()) {
					if (line.charAt(i)=='\\') { i+=2; continue; }
					if (line.charAt(i++)=='"') { break; }
				}
				if (i>line.length()||line.charAt(i-1)!='"') { fail("unterminated string"); }
				result.append(line,start,i); continue;
			}
			if (Character.isDigit(c)) {
				int start=i++;
				while (i<line.length()) {
					char n=line.charAt(i),previous=line.charAt(i-1);
					if (Character.isLetterOrDigit(n)||n=='_'||n=='.'||
					    (n=='+'||n=='-')&&(previous=='e'||previous=='E'||previous=='p'||previous=='P')) { i++; }
					else { break; }
				}
				result.append(line,start,i); continue;
			}
			if (Character.isLetter(c)||c=='_') {
				int start=i++;
				while (i<line.length()&&(Character.isLetterOrDigit(line.charAt(i))||line.charAt(i)=='_')) { i++; }
				String token=line.substring(start,i),value=macros.get(token);
				if (value==null) { result.append(token); continue; }
				if (!visiting.add(token)) { fail("recursive macro"); }
				if (token.equals("COMMS_DEVKEY")) { keyUsed=true; }
				result.append(expand(value,visiting)); visiting.remove(token);
			} else { result.append(c); i++; }
			if (result.length()>LIMIT) { fail("expanded source too large"); }
		}
		return result.toString();
	}

	private static String stripComments(String text) throws IOException {
		StringBuilder out=new StringBuilder(); boolean block=false,string=false;
		for (int i=0;i<text.length();i++) {
			char c=text.charAt(i),next=i+1<text.length()?text.charAt(i+1):0;
			if (block) {
				if (c=='*'&&next=='/') { block=false; i++; out.append(' '); }
				else if (c=='\n'||c=='\r') { out.append(c); }
			} else if (string) {
				out.append(c);
				if (c=='\\'&&i+1<text.length()) { out.append(text.charAt(++i)); }
				else if (c=='"') { string=false; }
			} else if (c=='"') { string=true; out.append(c); }
			else if (c=='/'&&next=='*') { block=true; i++; out.append(' '); }
			else if (c=='/'&&next=='/') {
				while (i+1<text.length()&&text.charAt(i+1)!='\n'&&text.charAt(i+1)!='\r') { i++; }
				out.append(' ');
			} else { out.append(c); }
		}
		if (block||string) { fail("unterminated comment or string"); }
		return out.toString();
	}

	private static String hash(byte[] bytes) {
		try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
		catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
	}

	private static boolean withPrivateFile(Path root,String source,Upload upload) throws IOException {
		Path temp=Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
		if (temp.startsWith(root)) { throw new IOException("Temporary directory is inside include root"); }
		for (Path p=temp;p!=null;p=p.getParent()) {
			if (Files.exists(p.resolve(".git"),LinkOption.NOFOLLOW_LINKS)) { throw new IOException("Temporary directory is inside a worktree"); }
		}
		Path dir=Files.createTempDirectory(temp,"jsl-hud-"),file=dir.resolve("expanded.lsl");
		try {
			protect(dir,true);
			Files.createFile(file);
			protect(file,false);
			Files.writeString(file,source,StandardCharsets.UTF_8,StandardOpenOption.WRITE);
			return upload.upload(file);
		} finally {
			try {
				Files.deleteIfExists(file);
				Files.delete(dir);
			} catch (IOException e) {
				fail("private temporary cleanup failed; inspect the system temporary directory");
			}
		}
	}

	private static void protect(Path path,boolean directory) throws IOException {
		PosixFileAttributeView posix=Files.getFileAttributeView(path,PosixFileAttributeView.class);
		if (posix!=null) {
			Set<PosixFilePermission> expected=directory?PosixFilePermissions.fromString("rwx------"):PosixFilePermissions.fromString("rw-------");
			posix.setPermissions(expected);
			if (!posix.readAttributes().permissions().equals(expected)) { throw new IOException("Private permissions unavailable"); }
			return;
		}
		AclFileAttributeView acl=Files.getFileAttributeView(path,AclFileAttributeView.class);
		if (acl==null) { throw new IOException("Private permissions unavailable"); }
		UserPrincipal owner=acl.getOwner();
		UserPrincipal user=path.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(System.getProperty("user.name"));
		if (!owner.equals(user)) { throw new IOException("Temporary owner mismatch"); }
		AclEntry entry=AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
			.setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
		acl.setAcl(List.of(entry));
		List<AclEntry> actual=acl.getAcl();
		if (actual.size()!=1||!actual.get(0).principal().equals(owner)||actual.get(0).type()!=AclEntryType.ALLOW) {
			throw new IOException("Private permissions unavailable");
		}
	}
}
