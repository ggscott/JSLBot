package net.coagulate.JSLBot.Packets;

import net.coagulate.JSLBot.Circuit;
import net.coagulate.JSLBot.Debug;
import net.coagulate.JSLBot.Packets.Messages.Lookup;
import net.coagulate.JSLBot.Packets.Messages.PacketAck;
import net.coagulate.JSLBot.Packets.Types.U16BE;
import net.coagulate.JSLBot.Packets.Types.U32BE;
import net.coagulate.JSLBot.Packets.Types.U8;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The layout of a Packet, which contains a Message of Blocks.
 *
 * @author Iain Price
 */
public class Packet {
	public final Set<Integer> appendedacks=new HashSet<>();
	private final Message message;
	byte flags;
	int  sequence;
	private volatile Transmission transmission;

	/** Request-scoped wire facts only; never retains packet bytes, agent/session IDs or message content. */
	public static final class Transmission {
		private int attempts,successes,failures,wireBytes,writtenBytes,flags,sequence,extraLength,queuedAcks,wireAcks;
		private Integer wireCode;
		private String peer,lastFailure="none";
		private boolean acknowledged;
		public synchronized void attempted(byte[] bytes,int written,int acks,String destination) {
			attempts++; wireBytes=bytes.length; writtenBytes=written; queuedAcks=acks; peer=destination;
			flags=Byte.toUnsignedInt(bytes[0]); sequence=ByteBuffer.wrap(bytes).getInt(1);
			extraLength=Byte.toUnsignedInt(bytes[5]);
			wireAcks=(flags&0x10)==0?0:Byte.toUnsignedInt(bytes[bytes.length-1]);
			wireCode=null;
			if ((flags&0x80)==0&&extraLength==0) {
				int first=Byte.toUnsignedInt(bytes[6]);
				if (first!=255) { wireCode=first; }
				else if (bytes.length>=8) {
					int second=Byte.toUnsignedInt(bytes[7]);
					if (second!=255) { wireCode=0xff00|second; }
					else if (bytes.length>=10) { wireCode=ByteBuffer.wrap(bytes).getInt(6); }
				}
			}
		}
		public synchronized void succeeded() { successes++; }
		public synchronized void failed(IOException error) { failures++; lastFailure=error.getClass().getSimpleName(); }
		public synchronized void acknowledged() { acknowledged=true; }
		public synchronized boolean submitted() { return successes>0; }
		public synchronized boolean circuitAckObserved() { return acknowledged; }
		public synchronized String describe() {
			if (attempts==0) { return "packetTx{not attempted; circuit ACK not observed}"; }
			return "packetTx{attempts="+attempts+", socketSuccesses="+successes+", socketFailures="+failures+
				", lastFailure="+lastFailure+", wireBytes="+wireBytes+", serializedBytes="+writtenBytes+
				", sequence="+Integer.toUnsignedString(sequence)+", flags=0x"+Integer.toHexString(flags)+
				", extraHeaderBytes="+extraLength+", wireMessageId="+(wireCode==null?"unknown (encoded/extra header)":"0x"+Integer.toHexString(wireCode))+
				", queuedAcks="+queuedAcks+", wireAckCount="+wireAcks+", peer="+peer+
				", circuitAckObserved="+acknowledged+"; socket success/ACK do not prove chat dispatch or listener entry}";
		}
	}
	public synchronized Transmission trackTransmission() {
		if (transmission==null) { transmission=new Transmission(); }
		return transmission;
	}
	@Nullable public Transmission transmission() { return transmission; }
	
	/**
	 * Wrap a message into a packet.
	 *
	 * @param m The message to encapsulate
	 */
	public Packet(final Message m) {
		message=m;
	}
	
	/**
	 * Convert a byte stream into Packet
	 *
	 * @param source ByteBuffer to decode
	 * @return Constructed Packet object
	 */
	@Nullable
	public static Packet decode(@Nonnull ByteBuffer source) {
		return source.hasRemaining()?frame(source).decode():null;
	}

	/** The ACK trailer is uncompressed and independent of the message schema. */
	public static Frame frame(ByteBuffer source) {
		ByteBuffer data=source.slice().order(ByteOrder.BIG_ENDIAN);
		byte flags=data.get();
		int sequence=data.getInt(),extra=Byte.toUnsignedInt(data.get());
		Set<Integer> acks=new HashSet<>();
		int end=data.limit();
		if ((flags&0x10)!=0) {
			if (!data.hasRemaining()) { throw new BufferUnderflowException(); }
			int count=Byte.toUnsignedInt(data.get(--end));
			end-=count*Integer.BYTES;
			if (end<=data.position()+extra) { throw new BufferUnderflowException(); }
			for (int i=0;i<count;i++) { acks.add(data.getInt(end+i*Integer.BYTES)); }
		}
		if (end<=data.position()+extra) { throw new BufferUnderflowException(); }
		data.limit(end).position(data.position()+extra);
		return new Frame(flags,sequence,acks,data.slice());
	}

	public record Frame(byte flags,int sequence,Set<Integer> appendedAcks,ByteBuffer body) {
		public boolean reliable() { return (flags&0x40)!=0; }
		@Nullable public Packet decode() { return decodeBody(this); }
	}

	@Nullable private static Packet decodeBody(Frame frame) {
		ByteBuffer source=frame.body().duplicate();
		byte flags=frame.flags();
		try {
			if ((flags&0x80)!=0) {
				@Nonnull final List<Byte> uncoded=new ArrayList<>();
				while (source.hasRemaining()) {
					final byte b=source.get();
					if (b==0) {
						final int qty=source.get()&0xff;
						for (int i=0;i<qty;i++) {
							uncoded.add((byte)0);
						}
					} else {
						uncoded.add(b);
					}
				}
				source=ByteBuffer.allocate(uncoded.size());
				for (final Byte b: uncoded) {
					source.put(b);
				}
				source.position(0);
			}
			
			
			// 1 2 or 4 byte message ID.  joy
			int code;
			final int codesize;
			int codebyte=Byte.toUnsignedInt(source.get());
			// basically:
			// 01-FE - 1 byte message codes
			// FF 01-FE 2 byte codes
			// FF FF 0001-FFFF 4 byte codes
			if (codebyte==0xff) {
				// 2 or 4 byte code
				codebyte=Byte.toUnsignedInt(source.get());
				if (codebyte==0xff) {
					codesize=4;
					codebyte=Byte.toUnsignedInt(source.get());
					code=codebyte<<8;
					codebyte=Byte.toUnsignedInt(source.get());
					code=code|codebyte;
					code=code|0xffff0000;
					
				} else {
					codesize=2;
					code=codebyte; // 1 byte ff, 1 byte code
					code=code|0xff00;
				}
			} else {
				codesize=1;
				code=codebyte&0xff;
			}

			@Nonnull final String messagetype=Lookup.lookup(code);
			if (Debug.PACKET) {
				System.out.println("Message ID "+Integer.toHexString(code)+" (len:"+codesize+"). Lookup is "+messagetype);
			}
			final Packet response;
			final Message message;
			// fun with reflection =)
			final Class<?> messageclass;
			try {
				messageclass=Class.forName("net.coagulate.JSLBot.Packets.Messages."+messagetype);
			} catch (final ClassNotFoundException e) {
				return null;
			}
			@Nonnull final Constructor<?> messageconstructor=messageclass.getConstructor();
			message=(Message)messageconstructor.newInstance(new Object[0]);
			response=new Packet(message);
			response.flags=flags;
			response.sequence=frame.sequence();
			response.appendedacks.addAll(frame.appendedAcks());
			// Block tolerates missing optional fields, but a partial PacketAck must never supply default IDs.
			if (message instanceof PacketAck&&(!source.hasRemaining()||
				source.remaining()<1+Byte.toUnsignedInt(source.get(source.position()))*Integer.BYTES)) {
				throw new BufferUnderflowException();
			}
			response.messageNullable().readBytes(source);
			return response;
		} catch (@Nonnull final NoSuchMethodException|
		                        SecurityException|
		                        InstantiationException|
		                        IllegalAccessException|
		                        IllegalArgumentException|
		                        InvocationTargetException ex) {
			throw new AssertionError("Construction error decoding Packet",ex);
		}
	}
	
	/**
	 * Get the message wrapped up in this Packet.
	 *
	 * @return The content message
	 */
	@Nullable
	public Message messageNullable() {
		return message;
	}
	
	/**
	 * Gets the Appended ACKS flag for this packet.
	 * Used by the Circuit driver which will remove these and process them.
	 *
	 * @return The appended acks flag
	 */
	public boolean getAck() {
		return (flags&0x10)!=0;
	}
	
	/**
	 * Set the Appended ACKs flag.
	 * For internal use by the Circuit driver which will opportunistically append acks.
	 *
	 * @param setto New value for the ACKs flag
	 */
	public void setAck(final boolean setto) {
		if (setto) {
			flags=(byte)(flags|((byte)0x10));
		} else {
			flags=(byte)(flags&((byte)(~0x10)));
		}
	}
	
	public int getSequence() {
		return sequence;
	}
	
	@Nonnull
	public Message message() {
		if (message==null) {
			throw new NullPointerException("Packet message is null");
		}
		return message;
	}
	
	/**
	 * Write this packet into a ByteBuffer.
	 *
	 * @param c   Circuit this packet will go over, provides sequence numbers.
	 * @param out ByteBuffer to write the packet into.
	 */
	public void write(@Nonnull final Circuit c,@Nonnull final ByteBuffer out) {
		// note this method might be called on a packet more than once (for retransmission), some things only should happen the first time, like:
		if (sequence==0) {
			// sequence number allocation
			sequence=c.getSequence();
			// registering for reliable transmission
			if (getReliable()) {
				c.requiresAck(this);
			}
		} else {
			// and if we're not the first attempt, well, by the book:
			setResent(true);
		}
		out.order(ByteOrder.BIG_ENDIAN);  // so says the documentation :/
		out.put(flags);
		out.putInt(sequence); // sequence number
		out.put((byte)0); // extra  header byte count
		switch (getFrequency()) {
			case Frequency.HIGH -> (new U8(getId())).write(out);
			case Frequency.MEDIUM -> (new U16BE((short)(0xff00+getId()))).write(out);
			case Frequency.LOW -> (new U32BE(0xffff0000+getId())).write(out);
			case Frequency.FIXED -> (new U32BE(getId())).write(out);
			default -> throw new IllegalArgumentException("Frequency invalid "+getFrequency());
		}
		messageNullable().writeBytes(out);
	}
	
	/**
	 * Get the reliable flag.
	 * Used by the Circuit driver which will note it needs to ACK this packet.
	 *
	 * @return The reliable flag on this packet.
	 */
	public boolean getReliable() {
		return (flags&0x40)!=0;
	}
	
	/**
	 * Set the reliable flag.
	 *
	 * @param setto Reliable value
	 */
	public void setReliable(final boolean setto) {
		if (setto) {
			flags=(byte)(flags|((byte)0x40));
		} else {
			flags=(byte)(flags&((byte)(~0x40)));
		}
	}
	
	public int getFrequency() {
		return messageNullable().getFrequency();
	}
	
	public int getId() {
		return messageNullable().getId();
	}
	
	public int size() {
		int total=messageSize();
		//System.out.println("message size "+total);
		total+=6; // flags, seq, zerobyte 'extra length' :P
		if (getFrequency()==Frequency.HIGH) {
			total=total+1;
		}
		if (getFrequency()==Frequency.MEDIUM) {
			total=total+2;
		}
		if (getFrequency()==Frequency.LOW||getFrequency()==Frequency.FIXED) {
			total=total+4;
		}
		//System.out.println("final message size "+total);
		return total;
	}
	
	public int messageSize() {
		return messageNullable().size();
	}
	
	@Nonnull
	@Override
	public String toString() {
		return dump();
	}
	
	@Nonnull
	public String dump() {
		@Nonnull StringBuilder acks=new StringBuilder();
		if (!appendedacks.isEmpty()) {
			acks=new StringBuilder(" [ACK:");
			@Nonnull String comma="";
			for (final Integer i: appendedacks) {
				acks.append(comma).append(i);
				comma=",";
			}
			acks.append("]");
		}
		@Nonnull String dump=getName()+":";
		if (this.getZeroCode()) {
			dump+="[Zero] ";
		}
		if (this.getReliable()) {
			dump+="[Reliable] ";
		}
		if (this.getResent()) {
			dump+="[Resent] ";
		}
		if (this.getAck()) {
			dump+="[Acks] ";
		}
		dump+="#"+sequence+messageDump();
		return dump+acks;
	}
	
	@Nonnull
	public String getName() {
		return messageNullable().getName();
	}
	
	/**
	 * Get the zerocoded flag
	 *
	 * @return True if this packet message is zerocoded
	 */
	public boolean getZeroCode() {
		return (flags&0x80)!=0;
	}
	
	/**
	 * Set the zerocoding flag.
	 *
	 * @param setto New value for zerocoding flag.
	 */
	public void setZeroCode(final boolean setto) {
		if (setto) {
			flags=(byte)(flags|((byte)0x80));
		} else {
			flags=(byte)(flags&((byte)(~0x80)));
		}
	}
	
	/**
	 * Gets the resent flag for this packet.
	 *
	 * @return True if this packet was resent by the server.
	 */
	public boolean getResent() {
		return (flags&0x20)!=0;
	}
	
	/**
	 * Set the Resent flag.
	 * For internal use by the Circuit driver
	 *
	 * @param setto New value for resent flag
	 * @see Circuit
	 */
	public void setResent(final boolean setto) {
		if (setto) {
			flags=(byte)(flags|((byte)0x20));
		} else {
			flags=(byte)(flags&((byte)(~0x20)));
		}
	}
	
	public String messageDump() {
		return messageNullable().dump();
	}
	
	public byte getFlags() {
		return flags;
	}
	
}
