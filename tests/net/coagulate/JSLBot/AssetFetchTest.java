package net.coagulate.JSLBot;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The read-only ranged asset GET used by the renderer, against a local loopback server (no grid, no real assets). */
class AssetFetchTest {
	static final byte[] DATA=new byte[1000];
	static { for (int i=0;i<DATA.length;i++) { DATA[i]=(byte)(i*7); } }
	interface Behaviour { void handle(com.sun.net.httpserver.HttpExchange exchange,List<String> log) throws Exception; }
	static void serve(Behaviour behaviour,java.util.function.Consumer<String> test,List<String> log) throws Exception {
		HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
		server.createContext("/cap",exchange->{
			log.add(exchange.getRequestURI().getRawQuery()+"|"+exchange.getRequestHeaders().getFirst("Range")+"|"+exchange.getRequestHeaders().getFirst("Accept"));
			try { behaviour.handle(exchange,log); } catch (Exception e) { throw new RuntimeException(e); } finally { exchange.close(); }
		});
		server.start();
		try { test.accept("http://127.0.0.1:"+server.getAddress().getPort()+"/cap/secret-token"); } finally { server.stop(0); }
	}
	static void ranged(com.sun.net.httpserver.HttpExchange exchange,List<String> log) throws Exception {
		String[] range=exchange.getRequestHeaders().getFirst("Range").replace("bytes=","").split("-");
		int from=Integer.parseInt(range[0]),to=Math.min(DATA.length-1,Integer.parseInt(range[1]));
		exchange.getResponseHeaders().add("Content-Range","bytes "+from+"-"+to+"/"+DATA.length);
		exchange.sendResponseHeaders(206,to-from+1); exchange.getResponseBody().write(Arrays.copyOfRange(DATA,from,to+1));
	}
	@Test void sendsAReadOnlyRangedGetForTheRequestedAssetAndReturnsExactlyThatRange() throws Exception {
		List<String> log=new ArrayList<>();
		serve(AssetFetchTest::ranged,base->{
			CAPS.AssetBytes mesh=CAPS.getAsset(base,"mesh_id=abc",100,50);
			assertEquals(206,mesh.httpStatus()); assertEquals(100,mesh.offset()); assertArrayEquals(Arrays.copyOfRange(DATA,100,150),mesh.data());
			CAPS.AssetBytes texture=CAPS.getAsset(base,"texture_id=abc",0,2000);
			assertEquals(DATA.length,texture.data().length);
		},log);
		assertEquals("mesh_id=abc|bytes=100-149|application/vnd.ll.mesh",log.get(0));
		assertEquals("texture_id=abc|bytes=0-1999|image/x-j2c",log.get(1));
	}
	@Test void aServerIgnoringRangesIsReadFromTheStartAndCapped() throws Exception {
		serve((exchange,log)->{ exchange.sendResponseHeaders(200,DATA.length); exchange.getResponseBody().write(DATA); },base->{
			CAPS.AssetBytes bytes=CAPS.getAsset(base,"mesh_id=abc",100,50);
			assertEquals(200,bytes.httpStatus()); assertEquals(0,bytes.offset());
			assertArrayEquals(Arrays.copyOf(DATA,150),bytes.data(),"Never reads more than offset+length from a server that ignored the range");
		},new ArrayList<>());
	}
	@Test void refusalsAreReturnedAsStatusesNotBypassed() throws Exception {
		for (int status: new int[]{403,404,503}) {
			List<String> log=new ArrayList<>();
			serve((exchange,l)->exchange.sendResponseHeaders(status,-1),base->{
				CAPS.AssetBytes bytes=CAPS.getAsset(base,"mesh_id=abc",0,10);
				assertEquals(status,bytes.httpStatus()); assertEquals(0,bytes.data().length);
			},log);
			assertEquals(1,log.size(),"One request, no retry with other credentials/URLs");
		}
	}
	@Test void transportFailuresNeverLeakTheCapabilityUrl() throws Exception {
		String url;
		try (var socket=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))) { url="http://127.0.0.1:"+socket.getLocalPort()+"/cap/secret-token"; }
		CAPS.AssetBytes bytes=CAPS.getAsset(url,"mesh_id=abc",0,10);
		assertEquals(0,bytes.httpStatus());
		assertFalse(bytes.detail().contains("secret-token")||bytes.detail().contains("http://"),bytes.detail());
		assertThrows(IllegalArgumentException.class,()->CAPS.getAsset(url,"mesh_id=abc",-1,10));
		assertThrows(IllegalArgumentException.class,()->CAPS.getAsset(url,"mesh_id=abc",0,0));
	}
}
