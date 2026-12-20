package net.coagulate.JSLBot.Render;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ViewsTest {
	@Test void worldDefaultsAreTheSixCompassViewsWithFixedWorldAxes() {
		List<Views.View> views=Views.parse("world",null);
		assertEquals(List.of("world-py","world-my","world-px","world-mx","world-pz","world-mz"),views.stream().map(Views.View::id).toList());
		assertArrayEquals(new double[]{0,1,0},views.get(0).toward(),1e-12,"north camera sits on +Y");
		assertArrayEquals(new double[]{1,0,0},views.get(2).toward(),1e-12,"east camera sits on +X");
		assertArrayEquals(new double[]{0,0,1},views.get(4).toward(),1e-12,"top camera sits on +Z");
		assertTrue(views.get(0).title().contains("NORTH")&&views.get(4).title().contains("TOP")&&views.get(5).title().contains("BOTTOM"));
		assertArrayEquals(new double[]{0,1,0},views.get(4).up(),1e-12,"top/bottom views use north as image up");
	}
	@Test void rootFrameUsesSignedAxesOnly() {
		assertEquals(6,Views.parse("root",null).size());
		assertThrows(IllegalArgumentException.class,()->Views.parse("root","north"));
		Views.View oblique=Views.parse("root"," +x+y+z ").get(0);
		assertEquals("root-pxpypz",oblique.id()); assertEquals(1/Math.sqrt(3),oblique.toward()[0],1e-12);
		assertTrue(oblique.title().contains("ROOT")&&oblique.title().contains("OBLIQUE"));
	}
	@Test void badOrAmbiguousRequestsAreRefused() {
		for (String bad: new String[]{"sideways","+x+x","north,north","+w","","+x+y+z+x"}) {
			if (bad.isEmpty()) { assertEquals(6,Views.parse("world",bad).size(),"blank means default"); continue; }
			assertThrows(IllegalArgumentException.class,()->Views.parse("world",bad),bad);
		}
		assertThrows(IllegalArgumentException.class,()->Views.parse("camera",null));
		assertEquals(2,Views.parse("world","Up , down").size());
	}
}
