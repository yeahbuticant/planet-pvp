package planetpvp;

import mindustry.content.*;
import mindustry.content.TechTree.TechNode;
import mindustry.ctype.UnlockableContent;
import mindustry.game.Objectives.*;
import mindustry.type.*;
import java.util.function.Predicate;
import java.util.StringJoiner;
import static mindustry.Vars.content;

/** Shared for menu hints and host validation. Campaign sector objectives are already complete. */
public final class Research {
    public static final String REQUEST = "ppvp-research", PAID = "ppvp-paid-", ROUTE = "ppvp-route";
    public static final String STOCK = "ppvp-stock";

    public static String encode(ItemSeq items) {
        var text = new StringJoiner(",");
        items.each((item, n) -> text.add(item.name + "=" + n));
        return text.toString();
    }

    public static ItemSeq decode(String text) {
        var items = new ItemSeq();
        if (!text.isEmpty()) for (String entry : text.split(",")) {
            int split = entry.indexOf('=');
            var item = content.item(entry.substring(0, split));
            if (item != null) items.set(item, Integer.parseInt(entry.substring(split + 1)));
        }
        return items;
    }
    public static boolean initial(UnlockableContent c) {
        return c.alwaysUnlocked || c instanceof SectorPreset || c == Blocks.coreShard || c == Blocks.coreBastion;
    }

    public static UnlockableContent missing(TechNode node, Predicate<UnlockableContent> knows) {
        if (node.parent != null && !knows.test(node.parent.content)) return node.parent.content;
        for (var objective : node.objectives) {
            if (objective instanceof mindustry.game.Objectives.Research r && !knows.test(r.content)) return r.content;
            if (objective instanceof Produce p && !knows.test(p.content)) return p.content;
        }
        return null;
    }
}
