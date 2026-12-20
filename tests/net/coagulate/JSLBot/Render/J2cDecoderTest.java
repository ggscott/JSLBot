package net.coagulate.JSLBot.Render;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Base64;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.*;

/** The in-repo JPEG 2000 decoder against original synthetic OpenJPEG-encoded fixtures (see fixtures/make_j2k_fixtures.py). */
class J2cDecoderTest {
	static int[] pattern(int w,int h,int x,int y) {
		int r=x*255/(w-1),g=y*255/(h-1),b=(x+y)*255/(w+h-2);
		if (x<w/4&&y>=h/2) { r=250; g=250; b=40; }
		if (x>=w/2&&y>=h*3/4) { r=30; g=200; b=230; }
		return new int[]{r,g,b};
	}
	static int alpha(int x,int y) { return (x/4+y/4)%2==0?255:80; }
	static byte[] reference(J2kFixtures.Case c) throws Exception {
		Inflater inflater=new Inflater(); inflater.setInput(Base64.getDecoder().decode(c.reference()));
		byte[] out=new byte[c.width()*c.height()*c.components()]; int n=0;
		while (n<out.length&&!inflater.finished()) { n+=inflater.inflate(out,n,out.length-n); }
		assertEquals(out.length,n); return out;
	}
	@Test void losslessStreamsDecodeToTheExactPatternForEveryProgressionTileAndPrecinctLayout() {
		int checked=0;
		for (J2kFixtures.Case c: J2kFixtures.CASES) {
			if (!c.lossless()) { continue; }
			J2cDecoder.Image image=J2cDecoder.decode(Base64.getDecoder().decode(c.codestream()),4096);
			assertEquals(c.width(),image.width(),c.name()); assertEquals(c.height(),image.height(),c.name());
			assertEquals(c.components(),image.components(),c.name()); assertFalse(image.truncated(),c.name());
			int n=image.components(); byte[] s=image.samples();
			for (int y=0;y<c.height();y++) { for (int x=0;x<c.width();x++) {
				int[] expected=pattern(c.width(),c.height(),x,y); int base=(y*c.width()+x)*n;
				if (n==1) { assertEquals(expected[1],s[base]&255,c.name()+" grey at "+x+","+y); continue; }
				for (int k=0;k<3;k++) { assertEquals(expected[k],s[base+k]&255,c.name()+" channel "+k+" at "+x+","+y); }
				if (n==4) { assertEquals(alpha(x,y),s[base+3]&255,c.name()+" alpha at "+x+","+y); }
			} }
			checked++;
		}
		assertEquals(4,checked);
	}
	@Test void lossyStreamsMatchOpenJpegsOwnDecodeToWithinRounding() throws Exception {
		int checked=0;
		for (J2kFixtures.Case c: J2kFixtures.CASES) {
			if (c.lossless()) { continue; }
			J2cDecoder.Image image=J2cDecoder.decode(Base64.getDecoder().decode(c.codestream()),4096);
			byte[] expected=reference(c);
			assertEquals(expected.length,image.samples().length,c.name());
			int worst=0; for (int i=0;i<expected.length;i++) { worst=Math.max(worst,Math.abs((expected[i]&255)-(image.samples()[i]&255))); }
			assertTrue(worst<=2,c.name()+" differs from the OpenJPEG decode by "+worst);
			checked++;
		}
		assertEquals(3,checked);
	}
	@Test void truncatedStreamsDecodeWhatWasReceivedAndSayTheyAreTruncated() throws Exception {
		J2kFixtures.Case c=J2kFixtures.CASES.stream().filter(x->x.name().equals("IRR_64_LAYERS")).findFirst().orElseThrow();
		byte[] full=Base64.getDecoder().decode(c.codestream()),reference=reference(c);
		double previous=-1;
		for (double fraction: new double[]{0.9,0.5,0.25}) {
			J2cDecoder.Image image=J2cDecoder.decode(Arrays.copyOf(full,(int)(full.length*fraction)),4096);
			assertTrue(image.truncated()); assertEquals(64,image.width()); assertEquals(64,image.height());
			long sum=0; for (int i=0;i<reference.length;i++) { sum+=Math.abs((reference[i]&255)-(image.samples()[i]&255)); }
			double mean=(double)sum/reference.length;
			assertTrue(mean<60,"A partial stream should still look like the image; mean error "+mean);
			assertTrue(mean>=previous,"Less data cannot give a closer image"); previous=mean;
		}
	}
	@Test void resolutionReductionKeepsTheWholeImageAtASmallerSize() {
		J2kFixtures.Case c=J2kFixtures.CASES.stream().filter(x->x.name().equals("IRR_64_LAYERS")).findFirst().orElseThrow();
		J2cDecoder.Image small=J2cDecoder.decode(Base64.getDecoder().decode(c.codestream()),16);
		assertEquals(16,small.width()); assertEquals(16,small.height());
		assertEquals(64,small.fullWidth()); assertEquals(64,small.fullHeight());
	}
	@Test void unreadableOrUnsupportedStreamsAreRejectedExplicitly() {
		byte[] good=Base64.getDecoder().decode(J2kFixtures.CASES.get(0).codestream());
		assertThrows(RuntimeException.class,()->J2cDecoder.decode(new byte[0],1024));
		assertThrows(RuntimeException.class,()->J2cDecoder.decode("not a codestream at all".getBytes(),1024));
		assertThrows(RuntimeException.class,()->J2cDecoder.decode(Arrays.copyOf(good,20),1024));
		byte[] corrupt=good.clone(); corrupt[2]=0; corrupt[3]=0; corrupt[4]=0;
		assertThrows(RuntimeException.class,()->J2cDecoder.decode(corrupt,1024));
	}
}
