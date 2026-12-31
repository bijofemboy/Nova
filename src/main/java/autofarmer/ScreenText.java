package autofarmer;

import net.minecraft.network.chat.Component;

import java.text.Normalizer;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Collects the titles, subtitles and action bar messages the server shows. */
public class ScreenText {
	private static final String SMALL = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡʏᴢ";
	private static final String PLAIN = "abcdefghijklmnopqrstuvwyz";
	private static final Queue<String> TEXTS = new ConcurrentLinkedQueue<>();

	// "549/2,676✎ Mana" above the hotbar; the second symbol is from the server's resource pack
	private static final Pattern MANA = Pattern.compile("([\\d,]+)/[\\d,]+[✎\ue003]");
	private static int mana = -1; // -1: not seen yet

	public static void seen(Component text) {
		if (text == null) return;
		Matcher match = MANA.matcher(text.getString().replaceAll("§.", ""));
		if (match.find()) mana = Integer.parseInt(match.group(1).replace(",", ""));
		if (AutoFarmer.fisher.running) TEXTS.add(plain(text.getString()));
	}

	/** False only if it is certain that there isn't enough. */
	static boolean hasMana(int cost) {
		return mana < 0 || mana >= cost;
	}

	/** Counts it right away, because the server only shows the new amount a little later. */
	static void spend(int cost) {
		if (mana >= 0) mana = Math.max(0, mana - cost);
	}

	/** The oldest text not looked at yet, or null. */
	static String next() {
		return TEXTS.poll();
	}

	static void clear() {
		TEXTS.clear();
	}

	/** Lower case, without color codes or fancy letters ("ʀᴇᴇʟ ɪɴ" becomes "reel in"). */
	static String plain(String text) {
		String clean = Normalizer.normalize(text.replaceAll("§.", ""), Normalizer.Form.NFKC).toLowerCase();
		StringBuilder out = new StringBuilder();
		for (char c : clean.toCharArray()) {
			int i = SMALL.indexOf(c);
			out.append(i >= 0 ? PLAIN.charAt(i) : c);
		}
		return out.toString().replaceAll("\\s+", " ").trim();
	}
}
