package net.coagulate.JSLBot;

import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Types.LLUUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;
import java.net.URI;
import java.util.Objects;
import java.util.logging.Logger;

import static java.util.logging.Level.SEVERE;

/**
 * Handles a region's CAPabilitieS, a map of URLs and named endpoints.
 *
 * @author Iain Price
 */
public final class CAPS extends Thread {
	public record MetadataDiagnostics(String phase,String streamRead,String llsdShape) {}
	private static final ThreadLocal<MetadataTrace> metadataTrace=new ThreadLocal<>();
	public static final class MetadataTrace implements AutoCloseable {
		private String phase="not-invoked",streamRead="not-read",llsdShape="not-parsed";
		private MetadataTrace() {}
		public MetadataDiagnostics snapshot() { return new MetadataDiagnostics(phase,streamRead,llsdShape); }
		@Override public void close() { metadataTrace.remove(); }
	}
	public static MetadataTrace traceMetadata() {
		if (metadataTrace.get()!=null) { throw new IllegalStateException("Metadata trace already active"); }
		MetadataTrace trace=new MetadataTrace(); metadataTrace.set(trace); return trace;
	}
	private final          Logger     log;
	// caps URL
	private final          String     caps;
	@Nonnull private final Circuit    circuit;
	// retrieved capabilities
	@Nullable private      LLSDMap    capabilities;
	@Nullable private      EventQueue eq;
	private                boolean    launched;
	
	/**
	 * Create and interrogate CAPS.
	 * Note: This just prepares the CAPS, you must complete the initialistion with either:
	 * You can call 'initialise()' and then 'launchEventQueue()' to connect in THIS thread.
	 * *OR* you can call start() which will perform both these operations in a background thread.
	 *
	 * @param circuit  Owning circuit
	 * @param capsseed CAPS url
	 */
	public CAPS(@Nonnull final Circuit circuit,final String capsseed) {
		log=circuit.getLogger("CAPS");
		caps=capsseed;
		this.circuit=circuit;
	}
	
	// ---------- INSTANCE ----------
	
	/**
	 * Initialises and launches the event queue, in a background thread
	 */
	@Override
	public void run() {
		try {
			initialise();
			launchEventQueue();
		} catch (@Nonnull final IOException e) {
			log.log(SEVERE,"CAPS setup failed: "+e,e);
		}
	}
	
	@Nonnull
	@Override
	public String toString() {
		return circuit+" / CAPS";
	}
	
	/**
	 * Initialise the CAPS - download the CAPS list from the server
	 */
	private void initialise() throws IOException {
		@Nonnull final LLSDArray req=BotUtils.getCAPSArray();
		@Nonnull final LLSD getcaps=new LLSD(req);
		capabilities=invokeXML(caps,getcaps);
	}
	
	/**
	 * Launch the event queue driver, if the CAPS exists, which it should
	 */
	private synchronized void launchEventQueue() {
		if (launched) {
			return;
		}
		launched=true;
		if (capabilities().containsKey("EventQueueGet")) {
			eq=new EventQueue(this,capabilities().get("EventQueueGet").toString());
			eq.setDaemon(true);
			eq.start();
			log.info("CAPS seed interrogated successfully; EventQueueGet driver launched");
		} else {
			log.severe(
					"CAPS seed interrogated successfully; There was NO EVENTQUEUEGET CAPABILITY!!! Without this we are unable to successfully change region circuits - we "+
					"are"+" bound to the present sim.  This is neither normal or expected behaviour.");
		}
	}
	
	/**
	 * Call a URL for an XML exchange
	 *
	 * @param url     Target URL
	 * @param content LLSD document to POST, or null if GET mode only
	 * @return LLSDMap response
	 *
	 * @throws IOException If there is a failure with the CAPS
	 */
	@Nullable
	public LLSDMap invokeXML(@Nullable final String url,@Nullable final LLSD content) throws IOException {
		return invokeXML(url,content,false);
	}

	@Nullable
	private LLSDMap invokeXML(@Nullable final String url,@Nullable final LLSD content,boolean singleValue) throws IOException {
		MetadataTrace trace=singleValue?metadataTrace.get():null;
		if (trace!=null) { trace.phase="request"; }
		if (url==null||url.isEmpty()) {
			throw new IllegalArgumentException("Null or empty URL passed.");
		}
		@Nonnull final HttpURLConnection connection=(HttpURLConnection)new URL(url).openConnection();
		@Nonnull byte[] postdata=new byte[0];
		if (content==null) {
			connection.setRequestMethod("GET");
			connection.setDoOutput(false);
		} else {
			postdata=(content.toXML()).getBytes(StandardCharsets.UTF_8);
			connection.setRequestProperty("Content-Length",Integer.toString(postdata.length));
			connection.setRequestMethod("POST");
			connection.setDoOutput(true);
		}
		connection.setConnectTimeout(15000);
		connection.setReadTimeout(15000);
		connection.setRequestProperty("Content-Type","application/llsd+xml");
		connection.setRequestProperty("charset","utf-8");
		connection.setUseCaches(false);
		if (content!=null) {
			try (@Nonnull final DataOutputStream wr=new DataOutputStream(connection.getOutputStream())) {
				wr.write(postdata);
			}
		}
		try {
			if (trace!=null) { trace.phase="opening-response"; }
			@Nonnull final Scanner s=new Scanner(connection.getInputStream()).useDelimiter("\\A");
			if (trace!=null) { trace.phase="reading-response"; }
			final String read=readResponse(s,trace);
			if (trace!=null) { trace.phase="parsing-response"; }
			LLSDMap response=parseResponse(read,singleValue);
			if (trace!=null) { trace.phase="complete"; }
			return response;
		} catch (final IOException e) {
			final InputStream errorStream=connection.getErrorStream();
			if (errorStream==null) {
				System.out.println("Error stream is null");
			} else {
				@Nonnull final Scanner errs=new Scanner(errorStream).useDelimiter("\\A");
				throw new IOException(((LLSDMap)(new LLSD(errs.next(),singleValue).getFirst())).get("error").toString(),e);
			}

			throw e;
		}
	}

	static String readResponse(Scanner scanner,MetadataTrace trace) {
		try { return scanner.next(); }
		finally {
			if (trace!=null) { trace.streamRead=scanner.ioException()==null?"no-read-error-observed":"read-error-observed"; }
		}
	}
	static LLSDMap parseResponse(String read,boolean singleValue) throws IOException {
		LLSD response=new LLSD(read,singleValue);
		MetadataTrace trace=singleValue?metadataTrace.get():null;
		if (trace!=null) {
			trace.llsdShape=response.valueCount()>1?"multiple-values":
				response.getFirst() instanceof LLSDMap?"map":response.getFirst()!=null?"non-map":
				response.valueCount()==0?"no-values":"undefined";
		}
		if (singleValue&&response.valueCount()>1) { throw new IOException("Malformed metadata response"); }
		return (LLSDMap)response.getFirst();
	}
	
	@Nonnull
	private LLSDMap capabilities() {
		if (capabilities==null) {
			throw new IllegalStateException("Accessing capabilities before it is ready");
		}
		return capabilities;
	}
	
	@Nonnull
	public String regionName() {
		return circuit.getRegionName();
	}
	
	public Logger getLogger(final String subspace) {
		return Logger.getLogger(log.getName()+"."+subspace);
	}
	
	// ----- Internal Instance -----
	@Nullable
	EventQueue eventqueue() {
		return eq;
	}
	
	/**
	 * Run a CAPS getDisplayNames event for a given UUID.
	 * Does /not/ use the cache, internal use only!
	 *
	 * @param agentid agent to lookup
	 * @throws MalformedURLException caps problem
	 * @throws IOException           caps problem
	 */
	void getNames(@Nonnull final LLUUID agentid) throws MalformedURLException, IOException {
		@Nullable final LLSDMap map=invokeCAPS("GetDisplayNames","/?ids="+agentid.toUUIDString(),null);
		if (map==null) {
			throw new IOException("getDisplayNames CAP returned a null map");
		}
		@Nonnull final LLSDArray agents=(LLSDArray)map.get("agents");
		for (final Object agento: agents) {
			@Nonnull final LLSDMap agent=(LLSDMap)agento;
			//System.out.println(agent.toXML());
			@Nonnull final LLSDUUID describedagent=(LLSDUUID)agent.get("id");
			@Nonnull final LLSDString displayname=(LLSDString)agent.get("display_name");
			@Nonnull final LLSDString firstname=(LLSDString)agent.get("legacy_first_name");
			@Nonnull final LLSDString lastname=(LLSDString)agent.get("legacy_last_name");
			@Nonnull final LLSDString username=(LLSDString)agent.get("username");
			Global.displayName(describedagent.toLLUUID(),displayname.toString());
			Global.firstName(describedagent.toLLUUID(),firstname.toString());
			Global.lastName(describedagent.toLLUUID(),lastname.toString());
			Global.userName(describedagent.toLLUUID(),username.toString());
		}
	}
	
	/**
	 * Call a specific cap, with a suffix and an optional document.
	 * The list of CAPS intially requested is configured in BotUtils.
	 *
	 * @param capname     Name of the CAP, as requested
	 * @param appendtocap URL suffix for the CAP
	 * @param content     LLSD Document to supply to the CAP
	 * @return The LLSDMap response
	 *
	 * @throws IOException If the CAP fails, or the CAP requested is not known to us
	 */
	@Nullable
	public LLSDMap invokeCAPS(final String capname,final String appendtocap,final LLSD content) throws IOException {
		final Atomic rawcap=capabilities().get(capname);
		if (rawcap==null) {
			//for (String cap:capabilities.keys()) { System.out.println("KNOWN CAP: "+cap); }
			throw new IOException("Unknown CAPS "+capname);
		}
		String cap=rawcap.toString();
		if ("GetExperienceInfo".equals(capname)&&appendtocap.startsWith("id/")&&!cap.endsWith("/")) { cap+="/"; }
		return invokeXML(cap+appendtocap,content,"GetMetadata".equals(capname));
	}

	/** Upload script source only to a one-shot uploader negotiated by this region's capability. */
	public LLSDMap uploadScript(final String capname,final LLSDMap request,final byte[] source) throws IOException {
		if (!"UpdateScriptTask".equals(capname)&&!"NewFileAgentInventory".equals(capname)) {
			throw new IllegalArgumentException("Only script capabilities are supported here");
		}
		if (source.length==0||source.length>1_000_000) { throw new IllegalArgumentException("Invalid script source size"); }
		Atomic raw=capabilities().get(capname);
		if (raw==null) { throw new IOException("Unknown CAPS "+capname); }
		LLSDMap response;
		try { response=invokeCAPS(capname,"",new LLSD(request)); }
		catch (IOException e) {
			// Transport exceptions can contain capability URLs, including in their causes.
			throw new IOException("Script CAPS "+capname+" negotiation failed: "+scriptDetail(e.getMessage()));
		}
		if (response==null) { throw new IOException("Empty script CAPS "+capname+" response"); }
		URI endpoint;
		try { endpoint=URI.create(raw.toString()); }
		catch (IllegalArgumentException e) { throw new IOException("Invalid script CAPS "+capname+" endpoint"); }
		return finishScriptUpload(capname,endpoint,response,source);
	}
	private static String scriptDetail(String text) {
		String redacted=Objects.toString(text,"<missing>").replaceAll("(?i)\\b[a-z][a-z0-9+.-]*://[^\\s<>\"']+","[URL redacted]")
			.replaceAll("\\p{Cntrl}"," ");
		return redacted.length()>512?redacted.substring(0,512)+"...":redacted;
	}
	private static String scriptResponse(LLSDMap response) {
		StringBuilder detail=new StringBuilder();
		for (String field:new String[]{"state","error","message","errors"}) {
			Atomic value=response.get(field);
			if (value==null&&!field.equals("state")) { continue; }
			if (!detail.isEmpty()) { detail.append("; "); }
			detail.append(field).append('=').append(scriptDetail(value==null?null:value instanceof LLSDString?value.toString():value.toXML()));
		}
		return detail+"; uploader="+(response.get("uploader")==null?"missing":"present");
	}
	static LLSDMap finishScriptUpload(String capname,URI endpoint,LLSDMap response,byte[] source) throws IOException {
		if (!"upload".equals(response.get("state")==null?null:response.get("state").toString())||
		    response.get("uploader")==null) { throw new IOException("Script upload "+capname+" negotiation failed: "+scriptResponse(response)); }
		if (response.get("upload_price")!=null&&
		    (!(response.get("upload_price") instanceof LLSDInteger price)||price.get()!=0)) {
			throw new IOException("Paid script uploads are not authorized");
		}
		URI uploader;
		try { uploader=URI.create(response.get("uploader").toString()); }
		catch (IllegalArgumentException e) { throw new IOException("Invalid script uploader URI: "+scriptResponse(response)); }
		if (!Objects.equals(endpoint.getScheme(),uploader.getScheme())||
		    !Objects.equals(endpoint.getHost(),uploader.getHost())||endpoint.getPort()!=uploader.getPort()||
		    uploader.getUserInfo()!=null||!("http".equals(uploader.getScheme())||"https".equals(uploader.getScheme()))) {
			throw new IOException("Uploader must have the negotiated HTTP(S) CAPS origin");
		}
		HttpURLConnection connection=(HttpURLConnection)uploader.toURL().openConnection();
		connection.setInstanceFollowRedirects(false); connection.setConnectTimeout(15000); connection.setReadTimeout(30000);
		connection.setRequestMethod("POST"); connection.setDoOutput(true); connection.setUseCaches(false);
		connection.setRequestProperty("Content-Type","application/octet-stream"); connection.setFixedLengthStreamingMode(source.length);
		try {
			try (var out=connection.getOutputStream()) { out.write(source); }
			if (connection.getResponseCode()!=200) { throw new IOException("Script uploader HTTP "+connection.getResponseCode()); }
			byte[] bytes;
			try (var in=connection.getInputStream()) { bytes=in.readNBytes(1_000_001); }
			if (bytes.length>1_000_000) { throw new IOException("Oversized script upload response"); }
			LLSDMap result=(LLSDMap)new LLSD(new String(bytes,StandardCharsets.UTF_8)).getFirst();
			if (!"complete".equals(result.get("state")==null?null:result.get("state").toString())) {
				throw new IOException("Script upload failed: "+scriptResponse(result));
			}
			if ("UpdateScriptTask".equals(capname)&&(!(result.get("compiled") instanceof LLSDBoolean compiled)||!compiled.get())) {
				throw new IOException("Script compilation failed: "+scriptResponse(result));
			}
			return result;
		} catch (IOException e) {
			throw new IOException("Script CAPS "+capname+": "+scriptDetail(e.getMessage()));
		} finally { connection.disconnect(); }
	}
	
	/** Result of {@link #fetchAsset}; {@code httpStatus} is 0 when no request could be made. Never contains a capability URL. */
	public record AssetBytes(int httpStatus,byte[] data,long offset,String detail) {}
	/**
	 * Read-only ranged GET of a mesh or texture through this region's own capability, exactly as a viewer does.
	 * No authentication is added or bypassed; any refusal is returned as an HTTP status for the caller to report.
	 *
	 * @param capname capability to use (GetMesh2, GetMesh, GetTexture or ViewerAsset)
	 * @param query   asset selector appended to the capability, e.g. {@code mesh_id=...} or {@code texture_id=...}
	 * @param length  bytes requested from {@code offset}; at most this many are read from a partial response and at most
	 *                {@code offset+length} from a server that ignores ranges
	 */
	public AssetBytes fetchAsset(final String capname,final String query,final long offset,final int length) {
		final Atomic rawcap=capabilities().get(capname);
		if (rawcap==null) { return new AssetBytes(0,new byte[0],0,"Capability "+capname+" is not offered by this region"); }
		return getAsset(rawcap.toString(),query,offset,length);
	}
	static AssetBytes getAsset(final String base,final String query,final long offset,final int length) {
		if (offset<0||length<=0||length>64_000_000) { throw new IllegalArgumentException("Invalid asset range"); }
		HttpURLConnection connection=null;
		try {
			connection=(HttpURLConnection)new URL(base+(base.contains("?")?"&":base.endsWith("/")?"?":"/?")+query).openConnection();
			connection.setRequestMethod("GET"); connection.setUseCaches(false);
			connection.setConnectTimeout(15000); connection.setReadTimeout(30000);
			connection.setRequestProperty("Range","bytes="+offset+"-"+(offset+length-1));
			connection.setRequestProperty("Accept",query.startsWith("mesh_id")?"application/vnd.ll.mesh":"image/x-j2c");
			final int code=connection.getResponseCode();
			if (code!=200&&code!=206) { return new AssetBytes(code,new byte[0],0,"HTTP "+code); }
			long start=code==206?offset:0;
			final String range=connection.getHeaderField("Content-Range");
			if (code==206&&range!=null) {
				final java.util.regex.Matcher m=java.util.regex.Pattern.compile("bytes\\s+(\\d+)-").matcher(range);
				if (m.find()) { start=Long.parseLong(m.group(1)); }
			}
			final long limit=code==206?length:offset+length;
			try (InputStream in=connection.getInputStream()) {
				return new AssetBytes(code,in.readNBytes((int)Math.min(limit,Integer.MAX_VALUE-8)),start,"");
			}
		} catch (IOException|RuntimeException e) {
			// Transport exceptions can embed the capability URL.
			return new AssetBytes(0,new byte[0],0,scriptDetail(e.getClass().getSimpleName()+": "+e.getMessage()));
		} finally { if (connection!=null) { connection.disconnect(); } }
	}
	/** True when this region's capability list includes {@code capname}. */
	public boolean hasCapability(final String capname) { return capabilities().get(capname)!=null; }

	@Nonnull
	Circuit circuit() {
		return circuit;
	}
	
	public void dump() {
		System.out.println(capabilities().toXML());
	}
	
}
