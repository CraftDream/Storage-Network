import java.util.*;

/**
 * Micro-benchmark of the two hot loops that were changed.
 * Uses plain Java stand-ins for the expensive MC calls so it can run headless:
 *  - "getHoverName().getString()" is modelled as a fresh String build per call
 *    (real: Component.translatable(...).getString() -> alloc + I18n lookup).
 *  - "canItemStacksStack" is modelled as item-id equality + tag-string equality.
 * Run: java SsnGuiBench.java
 */
public class SsnGuiBench {

  static String[] name;
  static int[] itemId;
  static String[] tag;
  static int[] count;

  static final Map<String, String> LANG = new HashMap<>();

  static String hoverNameCheap(int i) {
    // lower bound: one String concat
    return "item." + name[i];
  }

  static String hoverNameReal(int i) {
    // models Component.translatable(key).getString():
    // build key string, language map lookup, TranslatableContents-ish work, result alloc
    String key = "item." + name[i];
    String base = LANG.get(key);
    if (base == null) base = name[i];
    StringBuilder sb = new StringBuilder(base.length() + 4);
    sb.append(base);
    return sb.toString();
  }

  static String hoverName(int i) {
    return REALISTIC ? hoverNameReal(i) : hoverNameCheap(i);
  }

  static boolean REALISTIC = Boolean.parseBoolean(System.getProperty("real", "true"));

  static void init(int types) {
    Random r = new Random(42);
    name = new String[types];
    itemId = new int[types];
    tag = new String[types];
    count = new int[types];
    for (int i = 0; i < types; i++) {
      name[i] = "someword_" + Integer.toHexString(r.nextInt()) + "_item_" + i;
      itemId[i] = i;
      tag[i] = (i % 3 == 0) ? "{\"dmg\":" + i + "}" : "";
      count[i] = 1 + r.nextInt(4096);
      LANG.put("item." + name[i], "Some Word Item " + i);
    }
  }

  static long benchSortOld(int[] idx) {
    List<Integer> l = new ArrayList<>(idx.length);
    for (int i : idx) l.add(i);
    long t = System.nanoTime();
    l.sort((a, b) -> hoverName(a).compareToIgnoreCase(hoverName(b)));
    return System.nanoTime() - t;
  }

  static long benchSortNew(int[] idx) {
    List<Integer> l = new ArrayList<>(idx.length);
    for (int i : idx) l.add(i);
    long t = System.nanoTime();
    Map<Integer, String> keys = new IdentityHashMap<>(idx.length * 2);
    // note: Integer cache makes identity unreliable above 127; use HashMap in the bench
    Map<Integer, String> k2 = new HashMap<>(idx.length * 2);
    for (int i : l) k2.put(i, hoverName(i));
    l.sort((a, b) -> k2.get(a).compareToIgnoreCase(k2.get(b)));
    return System.nanoTime() - t;
  }

  // server: old O(slots*types) merge vs new bucket-by-item merge
  static long benchMergeOld(int slots, int types) {
    Random r = new Random(7);
    List<Integer> result = new ArrayList<>(); // holds item ids
    List<Integer> counts = new ArrayList<>();
    long t = System.nanoTime();
    for (int s = 0; s < slots; s++) {
      int id = r.nextInt(types);
      boolean merged = false;
      for (int k = 0; k < result.size(); k++) {
        if (result.get(k) == id) { // + tag compare in real code
          counts.set(k, counts.get(k) + 1);
          merged = true;
          break;
        }
      }
      if (!merged) { result.add(id); counts.add(1); }
    }
    return System.nanoTime() - t;
  }

  static long benchMergeNew(int slots, int types) {
    Random r = new Random(7);
    Map<Integer, int[]> buckets = new HashMap<>();
    List<Integer> result = new ArrayList<>();
    long t = System.nanoTime();
    for (int s = 0; s < slots; s++) {
      int id = r.nextInt(types);
      int[] bucketCount = buckets.computeIfAbsent(id, k -> new int[1]);
      if (bucketCount[0] == 0) result.add(id);
      bucketCount[0]++;
    }
    return System.nanoTime() - t;
  }

  static long time(Runnable r, int reps) {
    // warmup
    for (int i = 0; i < Math.max(3, reps / 3); i++) r.run();
    long best = Long.MAX_VALUE;
    for (int i = 0; i < reps; i++) {
      long t = System.nanoTime();
      r.run();
      best = Math.min(best, System.nanoTime() - t);
    }
    return best;
  }

  static long allocBytes(Runnable r) {
    com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
    long tid = Thread.currentThread().getId();
    long a = mx.getThreadAllocatedBytes(tid);
    r.run();
    long b = mx.getThreadAllocatedBytes(tid);
    return b - a;
  }

  public static void main(String[] a) {
    init(64);
    // per-call cost of one "getHoverName().getString()" proxy
    long t = System.nanoTime();
    int n = 2_000_000;
    int sink = 0;
    for (int i = 0; i < n; i++) sink += hoverName(i & 63).length();
    double perCallNs = (System.nanoTime() - t) / (double) n;
    System.out.printf("mode=%s  hoverName() proxy = %.1f ns/call (sink=%d)%n",
        REALISTIC ? "realistic" : "cheap", perCallNs, sink);

    System.out.println("=== CLIENT: one filter+sort of the item grid (per rebuild) ===");
    System.out.printf("%8s %12s %12s %9s %10s %10s%n", "types", "old (ms)", "new (ms)", "speedup", "old alloc", "new alloc");
    for (int types : new int[]{500, 1500, 3000, 6000, 12000}) {
      init(types);
      int[] idx = new int[types];
      for (int i = 0; i < types; i++) idx[i] = i;
      final int[] f = idx;
      long o = time(() -> benchSortOld(f), 30);
      long nn = time(() -> benchSortNew(f), 30);
      long oa = allocBytes(() -> benchSortOld(f));
      long na = allocBytes(() -> benchSortNew(f));
      System.out.printf("%8d %12.3f %12.3f %8.1fx %9.1fKB %9.1fKB%n",
          types, o / 1e6, nn / 1e6, (double) o / nn, oa / 1024.0, na / 1024.0);
    }

    System.out.println();
    System.out.println("=== SERVER: merge all chest slots into item list ===");
    System.out.printf("%8s %8s %14s %14s %10s%n", "chests", "slots", "old (ms)", "new (ms)", "speedup");
    for (int chests : new int[]{20, 50, 100, 200}) {
      int slots = chests * 27;
      int types = Math.min(600, chests * 8);
      int nm = slots, ty = types;
      long o = time(() -> benchMergeOld(nm, ty), 10);
      long nw = time(() -> benchMergeNew(nm, ty), 10);
      System.out.printf("%8d %8d %14.3f %14.3f %9.1fx%n", chests, slots, o / 1e6, nw / 1e6, (double) o / nw);
    }
  }
}
