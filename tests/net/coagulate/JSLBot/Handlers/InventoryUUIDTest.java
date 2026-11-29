package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Types.LLUUID;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class InventoryUUIDTest {
	@Test void primMetadataAcceptsDevelopUuidRepresentationsButRejectsMalformedValues() throws Exception {
		String id="11111111-2222-3333-4444-555555555555";
		LLSDMap data=new LLSDMap();
		data.put("owner_id",new LLSDUUID(new LLUUID(id)));
		assertEquals(id,Inventory.primUUID(data,"owner_id"));
		data.put("owner_id",new LLSDString(id));
		assertEquals(id,Inventory.primUUID(data,"owner_id"));
		data.put("owner_id",new LLSDString(id.replace("-","")));
		assertEquals(id,Inventory.primUUID(data,"owner_id"));
		data.put("owner_id",new LLSDString("not-a-uuid"));
		assertThrows(IOException.class,()->Inventory.primUUID(data,"owner_id"));
	}
}
