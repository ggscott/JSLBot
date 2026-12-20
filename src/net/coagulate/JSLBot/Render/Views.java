package net.coagulate.JSLBot.Render;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Named camera directions around a fixed object, in either the world frame (+X east, +Y north, +Z up) or the root's own frame. */
public final class Views {
	private Views() {}
	public static final List<String> WORLD_DEFAULT=List.of("north","south","east","west","top","bottom");
	public static final List<String> ROOT_DEFAULT=List.of("+x","-x","+y","-y","+z","-z");
	private static final Pattern AXES=Pattern.compile("(?:[+-][xyz]){1,3}");
	private static final Map<String,String> ALIASES=Map.of("north","+y","south","-y","east","+x","west","-x",
		"top","+z","up","+z","bottom","-z","down","-z");
	/** @param toward unit direction from the object to the camera, in the named frame; @param up up hint in that frame */
	public record View(String id,String frame,String title,double[] toward,double[] up) {}

	public static List<View> parse(String frame,String spec) {
		if (!frame.equals("world")&&!frame.equals("root")) { throw new IllegalArgumentException("frame must be world, root or both"); }
		List<String> tokens=spec==null||spec.isBlank()?(frame.equals("world")?WORLD_DEFAULT:ROOT_DEFAULT):
			Arrays.stream(spec.split("[,;]")).map(String::trim).filter(s->!s.isEmpty()).toList();
		if (tokens.isEmpty()||tokens.size()>24) { throw new IllegalArgumentException("Supply 1..24 views"); }
		List<View> result=new ArrayList<>(); Set<String> seen=new HashSet<>();
		for (String raw: tokens) {
			String token=raw.toLowerCase(Locale.ROOT).replace(" ","");
			String axes=ALIASES.getOrDefault(token,token);
			if (!frame.equals("world")&&ALIASES.containsKey(token)) {
				throw new IllegalArgumentException("Compass names are world-frame only; use +x/-x/+y/-y/+z/-z for the root frame: "+raw);
			}
			if (!AXES.matcher(axes).matches()) { throw new IllegalArgumentException("Unknown view '"+raw+"'; use compass names (world) or signed axes such as +x, -y+z, +x+y+z"); }
			double[] toward=new double[3]; StringBuilder id=new StringBuilder(frame).append('-'); List<String> parts=new ArrayList<>();
			Matcher m=Pattern.compile("([+-])([xyz])").matcher(axes);
			boolean[] used=new boolean[3];
			while (m.find()) {
				int axis="xyz".indexOf(m.group(2));
				if (used[axis]) { throw new IllegalArgumentException("Axis repeated in view '"+raw+"'"); }
				used[axis]=true; toward[axis]=m.group(1).equals("+")?1:-1;
				id.append(m.group(1).equals("+")?'p':'m').append(m.group(2)); parts.add(m.group(1)+m.group(2).toUpperCase(Locale.ROOT));
			}
			double[] unit=Camera.unit(toward);
			String name=frame.equals("world")&&ALIASES.containsKey(token)?token.toUpperCase(Locale.ROOT)+" ("+parts.get(0)+")":String.join("",parts);
			if (frame.equals("world")&&!ALIASES.containsKey(token)&&parts.size()==1) { name=compass(parts.get(0))+" ("+parts.get(0)+")"; }
			String title="FROM "+(frame.equals("root")?"ROOT ":"")+name+(parts.size()>1?" OBLIQUE":"");
			double[] up=Math.abs(unit[2])>0.98?new double[]{0,1,0}:new double[]{0,0,1};
			if (!seen.add(id.toString())) { throw new IllegalArgumentException("Duplicate view "+raw); }
			result.add(new View(id.toString(),frame,title,unit,up));
		}
		return List.copyOf(result);
	}
	private static String compass(String signedAxis) {
		return switch (signedAxis) { case "+X"->"EAST"; case "-X"->"WEST"; case "+Y"->"NORTH"; case "-Y"->"SOUTH"; case "+Z"->"TOP"; default->"BOTTOM"; };
	}
}
