package net.coagulate.JSLBot.Packets.Messages;

import net.coagulate.JSLBot.Packets.Block;
import net.coagulate.JSLBot.Packets.Sequence;
import net.coagulate.JSLBot.Packets.Types.Variable2;

public class LargeGenericMessage_bParamList extends Block {
	@Sequence(0) public Variable2 vparameter=new Variable2();
}
