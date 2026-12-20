package net.coagulate.JSLBot.Packets.Messages;

import net.coagulate.JSLBot.Packets.*;
import java.util.List;

public class LargeGenericMessage extends Block implements Message {
	public int getFrequency() { return Frequency.LOW; }
	public int getId() { return 430; }
	public String getName() { return "LargeGenericMessage"; }
	@Sequence(0) public GenericMessage_bAgentData bagentdata=new GenericMessage_bAgentData();
	@Sequence(1) public GenericMessage_bMethodData bmethoddata=new GenericMessage_bMethodData();
	@Sequence(2) public List<LargeGenericMessage_bParamList> bparamlist;
}
