import java.util.*;

/**
 * Micro-benchmark for the NEW global-network hot paths (headless, plain-Java model of the
 * algorithm cost, not the MC object cost):
 *   - aggregateStacks(): GlobalNetwork.getStacks() = iterate ALL networks, merge by item+tag.
 *   - aggregateAmount():  GlobalNetwork.getAmount()  = sum of per-network scans.
 *   - requestRoute():     GlobalNetwork.request()    = walk networks until `size` satisfied.
 * Baseline = single network (what a block terminal / old behaviour did).
 *
 * Run: java GlobalAggBench.java
 */
public class GlobalAggBench {

  static final class Net {
    int[] item = new int[0];
    String[] tag = new String[0];
    int[] count = new int[0];
  }

  static List<Net> make(int nets, int stacksPerNet, int distinctItems) {
    Random r = new Random(7);
    List<Net> list = new ArrayList<>();
    for (int n = 0; n < nets; n++) {
      Net net = new Net();
      net.item = new int[stacksPerNet];
      net.tag = new String[stacksPerNet];
      net.count = new int[stacksPerNet];
      for (int i = 0; i < stacksPerNet; i++) {
        net.item[i] = r.nextInt(distinctItems);
        net.tag[i] = (i % 5 == 0) ? ("{\"dmg\":" + i + "}") : "";
        net.count[i] = 1 + r.nextInt(64);
      }
      list.add(net);
    }
    return list;
  }

  static int aggregateStacks(List<Net> nets) {
    Map<String, Integer> merged = new LinkedHashMap<>();
    for (Net net : nets) {
      for (int i = 0; i < net.item.length; i++) {
        String key = net.item[i] + "|" + net.tag[i];
        merged.merge(key, net.count[i], Integer::sum);
      }
    }
    return merged.size();
  }

  static long aggregateAmount(List<Net> nets) {
    long total = 0;
    for (Net net : nets) {
      for (int i = 0; i < net.item.length; i++) {
        total += net.count[i];
      }
    }
    return total;
  }

  static int requestRoute(List<Net> nets, int wantedItem, int size) {
    int got = 0;
    for (Net net : nets) {
      if (got >= size) break;
      for (int i = 0; i < net.item.length && got < size; i++) {
        if (net.item[i] == wantedItem) {
          int take = Math.min(net.count[i], size - got);
          got += take;
        }
      }
    }
    return got;
  }

  static long timeNs(Runnable r, int iters) {
    // warmup
    for (int i = 0; i < Math.max(3, iters / 3); i++) r.run();
    long best = Long.MAX_VALUE;
    for (int rep = 0; rep < 7; rep++) {
      long t = System.nanoTime();
      for (int i = 0; i < iters; i++) r.run();
      long d = System.nanoTime() - t;
      if (d < best) best = d;
    }
    return best / iters;
  }

  public static void main(String[] a) {
    System.out.println("=== GlobalNetwork hot-path micro-benchmark (best of 7, ns per call) ===");
    System.out.printf("%-8s %-8s %-14s %-14s %-14s %-14s%n",
        "nets", "stacks", "aggStacks", "aggAmount", "requestRoute", "singleNet");
    int stacks = 400, distinct = 300;
    for (int nets : new int[]{1, 5, 10, 25, 50, 100}) {
      List<Net> list = make(nets, stacks, distinct);
      long s = timeNs(() -> aggregateStacks(list), 2000);
      long am = timeNs(() -> aggregateAmount(list), 2000);
      long rq = timeNs(() -> requestRoute(list, 3, 640), 2000);
      final List<Net> single = list.subList(0, 1);
      long s1 = timeNs(() -> aggregateStacks(single), 2000);
      System.out.printf("%-8d %-8d %-14.1f %-14.1f %-14.1f %-14.1f%n",
          nets, (long) nets * stacks, s / 1000.0, am / 1000.0, rq / 1000.0, s1 / 1000.0);
    }
    System.out.println("(units: microseconds/call; aggregateStacks ~= one GUI refresh of a remote)");
  }
}
