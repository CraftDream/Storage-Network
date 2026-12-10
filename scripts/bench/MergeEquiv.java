import java.util.*;

/**
 * Proves the merge refactor is behaviour-preserving.
 *
 * old: for each incoming stack, linear-scan the WHOLE result list, merge into the first
 *      stack that satisfies the full predicate (item + tag + caps), else append.
 * new: bucket candidates by item id first, then run the SAME full predicate inside the bucket.
 *
 * If bucketing were dropping the NBT (or caps) comparison, the two outputs would differ.
 * Run: java MergeEquiv.java
 */
public class MergeEquiv {

  static final class S {
    final int item;
    final String tag;
    final String caps;
    int count;

    S(int item, String tag, String caps, int count) {
      this.item = item;
      this.tag = tag;
      this.caps = caps;
      this.count = count;
    }

    S copy() { return new S(item, tag, caps, count); }
  }

  // exactly what ItemHandlerHelper.canItemStacksStack does: item + tag + caps compatibility
  static boolean same(S a, S b) {
    return a.item == b.item
        && Objects.equals(a.tag, b.tag)
        && Objects.equals(a.caps, b.caps);
  }

  static List<S> oldMerge(List<S> in) {
    List<S> out = new ArrayList<>();
    for (S s : in) {
      boolean merged = false;
      for (S e : out) {
        if (same(s, e)) { e.count += s.count; merged = true; break; }
      }
      if (!merged) out.add(s.copy());
    }
    return out;
  }

  static List<S> newMerge(List<S> in) {
    List<S> out = new ArrayList<>();
    Map<Integer, List<S>> buckets = new HashMap<>();
    for (S s : in) {
      List<S> b = buckets.computeIfAbsent(s.item, k -> new ArrayList<>());
      boolean merged = false;
      for (S e : b) {
        if (same(s, e)) { e.count += s.count; merged = true; break; }
      }
      if (!merged) { S copy = s.copy(); b.add(copy); out.add(copy); }
    }
    return out;
  }

  public static void main(String[] a) {
    Random r = new Random(123);
    String[] tags = {"", "", "{dmg:1}", "{dmg:2}", "{Enchantments:[{id:sharpness,lvl:1}]}",
        "{CustomModelData:5}", "{display:{Name:'\"Special\"'}}"};
    int failures = 0;
    long totalStacks = 0, totalTypes = 0;
    for (int trial = 0; trial < 500; trial++) {
      int stacks = 50 + r.nextInt(6000);
      int itemIds = 1 + r.nextInt(400);
      List<S> in = new ArrayList<>(stacks);
      for (int i = 0; i < stacks; i++) {
        String tag = tags[r.nextInt(tags.length)];
        String caps = (r.nextInt(50) == 0) ? "caps" + r.nextInt(3) : null;
        in.add(new S(r.nextInt(itemIds), tag, caps, 1 + r.nextInt(64)));
      }
      List<S> o = oldMerge(in);
      List<S> n = newMerge(in);
      boolean ok = o.size() == n.size();
      if (ok) {
        for (int i = 0; i < o.size(); i++) {
          S x = o.get(i), y = n.get(i);
          if (x.item != y.item || !Objects.equals(x.tag, y.tag) || !Objects.equals(x.caps, y.caps) || x.count != y.count) {
            ok = false;
            break;
          }
        }
      }
      if (!ok) failures++;
      totalStacks += stacks;
      totalTypes += o.size();
    }
    System.out.println("trials=500  failures=" + failures);
    System.out.println("total input stacks=" + totalStacks + "  total output entries=" + totalTypes);
    System.out.println(failures == 0 ? "RESULT: IDENTICAL (order + grouping + merged counts)" : "RESULT: MISMATCH!");
  }
}
