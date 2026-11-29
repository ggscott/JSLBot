package net.coagulate.JSLBot;

import com.sun.net.httpserver.HttpServer;
import net.coagulate.JSLBot.LLSD.*;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class ScriptUploadTest {
	@Test void binaryUploadChecksCompilationAndRejectsForeignOriginBeforeSending() throws Exception {
		HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
		AtomicReference<byte[]> received=new AtomicReference<>();
		AtomicBoolean compiled=new AtomicBoolean(true);
		AtomicInteger posts=new AtomicInteger();
		server.createContext("/upload",exchange->{
			posts.incrementAndGet(); received.set(exchange.getRequestBody().readAllBytes());
			assertEquals("application/octet-stream",exchange.getRequestHeaders().getFirst("Content-Type"));
			byte[] body=("<llsd><map><key>state</key><string>complete</string><key>compiled</key><boolean>"+
			             (compiled.get()?"1":"0")+"</boolean></map></llsd>").getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200,body.length); exchange.getResponseBody().write(body); exchange.close();
		});
		server.start();
		try {
			String url="http://127.0.0.1:"+server.getAddress().getPort()+"/upload";
			LLSDMap negotiated=new LLSDMap();
			negotiated.put("state",new LLSDString("upload")); negotiated.put("uploader",new LLSDString(url));
			byte[] source="default { state_entry() {} }".getBytes(StandardCharsets.UTF_8);
			CAPS.finishScriptUpload("UpdateScriptTask",URI.create(url),negotiated,source);
			assertArrayEquals(source,received.get());
			compiled.set(false);
			assertTrue(assertThrows(IOException.class,()->CAPS.finishScriptUpload("UpdateScriptTask",URI.create(url),negotiated,source))
			           .getMessage().contains("compilation"));
			int count=posts.get();
			assertThrows(IOException.class,()->CAPS.finishScriptUpload("UpdateScriptTask",URI.create("https://other.invalid/"),negotiated,source));
			negotiated.put("upload_price",new LLSDInteger(10));
			assertThrows(IOException.class,()->CAPS.finishScriptUpload("NewFileAgentInventory",URI.create(url),negotiated,source));
			assertEquals(count,posts.get());
		} finally { server.stop(0); }
	}
}
