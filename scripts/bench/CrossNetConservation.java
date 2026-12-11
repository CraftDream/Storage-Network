import java.util.*;

/**
 * Conservation test for the cross-network routing ALGORITHM (headless model).
 *
 * It models exactly the logic in NetworkModule/GlobalNetwork:
 *   - network insert = two passes over storages: (1) top up matching partial stacks, (2) empty slots
 *   - global insert   = walk networks, inserting the remainder into each
 *   - global request  = walk networks, extracting up to `size` from each
 *   - getStacks()      = merge every network's stacks by item+tag
 *
 * Invariant (this is "no dupe / no loss"):
 *   for every item type, (count across ALL networks) + (count in player hand) is constant,
 *   across arbitrary random request/insert operations.
 *
 * Run: java CrossNetConservation.java
 */
public class CrossNetConservation {

  static final int MAX = 64;

  static final class Slot {
    int item = -1;
    String tag = "";
    int count = 0;
  }

  static final class Storage {
    final Slot[] slots;
    Storage(int n) {
      slots = new Slot[n];
      for (int i = 0; i < n; i++) slots[i] = new Slot();
    }
  }

  static final class Network {
    final List<Storage> storages = new ArrayList<>();
  }

  // ---------- per-network operations (mirror NetworkModule) ----------
  static int netAmount(Network net, int item, String tag, boolean nbtStrict) {
    int t = 0;
    for (Storage st : net.storages)
      for (Slot s : st.slots)
        if (s.item == item && s.count > 0 && (!nbtStrict || Objects.equals(s.tag, tag))) t += s.count;
    return t;
  }

  static Map<String, Integer> netRequest(Network net, int item, String tag, boolean nbtStrict, int size) {
    Map<String, Integer> got = new LinkedHashMap<>();
    int taken = 0;
    String lock = null; // real NetworkModule narrows to the first extracted tag
    for (Storage st : net.storages) {
      for (Slot s : st.slots) {
        if (taken >= size) break;
        boolean okItem = s.item == item && s.count > 0;
        boolean okTag = (lock != null) ? Objects.equals(s.tag, lock) : (!nbtStrict || Objects.equals(s.tag, tag));
        if (okItem && okTag) {
          int take = Math.min(s.count, size - taken);
          s.count -= take;
          taken += take;
          got.merge(item + "|" + s.tag, take, Integer::sum);
          if (lock == null) lock = s.tag;
        }
      }
    }
    return got;
  }

  static int netInsert(Network net, int item, String tag, int remaining) {
    // pass 1: top up matching partial stacks
    for (Storage st : net.storages) {
      for (Slot s : st.slots) {
        if (remaining <= 0) break;
        if (s.item == item && Objects.equals(s.tag, tag) && s.count > 0 && s.count < MAX) {
          int add = Math.min(MAX - s.count, remaining);
          s.count += add;
          remaining -= add;
        }
      }
    }
    // pass 2: empty slots
    for (Storage st : net.storages) {
      for (Slot s : st.slots) {
        if (remaining <= 0) break;
        if (s.item == -1 || s.count == 0) {
          int add = Math.min(MAX, remaining);
          s.item = item;
          s.tag = tag;
          s.count = add;
          remaining -= add;
        }
      }
    }
    return remaining;
  }

  // mirror NetworkModule.tidyNetwork + consolidateGroup (per network): repack identical stacks
  static void netTidy(Network net) {
    Map<String, List<Slot>> groups = new LinkedHashMap<>();
    for (Storage st : net.storages)
      for (Slot s : st.slots)
        if (s.item >= 0 && s.count > 0)
          groups.computeIfAbsent(s.item + "|" + s.tag, k -> new ArrayList<>()).add(s);
    for (List<Slot> locs : groups.values()) {
      if (locs.size() < 2) continue;
      long total = 0;
      for (Slot s : locs) total += s.count;
      int gItem = locs.get(0).item;
      String gTag = locs.get(0).tag;
      int[] desired = new int[locs.size()];
      long rem = total;
      for (int i = 0; i < locs.size(); i++) {
        desired[i] = (int) Math.min(MAX, rem);
        rem -= desired[i];
      }
      // Pass A: pull excess out
      long pool = 0;
      for (int i = 0; i < locs.size(); i++) {
        Slot s = locs.get(i);
        if (s.count > desired[i]) {
          pool += s.count - desired[i];
          s.count = desired[i];
          if (s.count == 0) s.item = -1;
        }
      }
      // Pass B: fill deficits
      for (int i = 0; i < locs.size(); i++) {
        Slot s = locs.get(i);
        int need = desired[i] - s.count;
        if (need > 0 && pool > 0) {
          int give = (int) Math.min(need, pool);
          if (s.count == 0) { s.item = gItem; s.tag = gTag; }
          s.count += give;
          pool -= give;
        }
      }
      if (pool != 0) fail("tidy leftover " + pool); // total must be conserved
    }
  }

  // ---------- global operations (mirror GlobalNetwork) ----------
  static Map<String, Integer> globalRequest(List<Network> nets, int item, String tag, boolean nbtStrict, int size) {
    Map<String, Integer> got = new LinkedHashMap<>();
    int taken = 0;
    String gLock = null; // after the first network yields a tag, later networks must match it
    for (Network net : nets) {
      if (taken >= size) break;
      boolean strict = nbtStrict || gLock != null;
      String t = (gLock != null) ? gLock : tag;
      Map<String, Integer> part = netRequest(net, item, t, strict, size - taken);
      for (var e : part.entrySet()) {
        got.merge(e.getKey(), e.getValue(), Integer::sum);
        taken += e.getValue();
        if (gLock == null) gLock = e.getKey().substring(e.getKey().indexOf('|') + 1);
      }
    }
    return got;
  }

  static int globalInsert(List<Network> nets, int item, String tag, int count) {
    int remaining = count;
    for (Network net : nets) {
      if (remaining <= 0) break;
      remaining = netInsert(net, item, tag, remaining);
    }
    return remaining; // not inserted
  }

  static Map<String, Integer> globalStacks(List<Network> nets) {
    Map<String, Integer> merged = new LinkedHashMap<>();
    for (Network net : nets)
      for (Storage st : net.storages)
        for (Slot s : st.slots)
          if (s.item >= 0 && s.count > 0)
            merged.merge(s.item + "|" + s.tag, s.count, Integer::sum);
    return merged;
  }

  // total across networks only
  static Map<String, Integer> netTotals(List<Network> nets) {
    return globalStacks(nets);
  }

  public static void main(String[] args) {
    Random r = new Random(12345);
    int trials = args.length > 0 ? Integer.parseInt(args[0]) : 300;
    int opsPerTrial = args.length > 1 ? Integer.parseInt(args[1]) : 400;
    int maxNets = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int itemTypes = args.length > 3 ? Integer.parseInt(args[3]) : 12;
    System.out.println("STRESS: trials=" + trials + " ops/trial=" + opsPerTrial + " maxNets=" + maxNets + " itemTypes=" + itemTypes
        + " -> up to " + ((long) trials * opsPerTrial) + " ops");
    long checks = 0;
    for (int trial = 0; trial < trials; trial++) {
      int netCount = 1 + r.nextInt(maxNets);
      List<Network> nets = new ArrayList<>();
      for (int n = 0; n < netCount; n++) {
        Network net = new Network();
        int stCount = 1 + r.nextInt(4);
        for (int s = 0; s < stCount; s++) {
          Storage st = new Storage(3 + r.nextInt(6));
          for (Slot slot : st.slots) {
            if (r.nextInt(100) < 60) { // 60% filled
              slot.item = r.nextInt(itemTypes);
              slot.tag = (r.nextInt(100) < 20) ? ("t" + slot.item) : "";
              slot.count = 1 + r.nextInt(MAX);
            }
          }
          net.storages.add(st);
        }
        nets.add(net);
      }
      // held = player hand: item -> count ("...|tag")
      Map<String, Integer> held = new HashMap<>();

      // invariant snapshot BEFORE
      Map<String, Integer> before = new HashMap<>(netTotals(nets));
      before.merge("__HELD__", total(held), Integer::sum);

      for (int op = 0; op < opsPerTrial; op++) {
        Map<String, Integer> t0 = combined(nets, held);
        int pick = r.nextInt(100);
        if (pick < 45) {
          // REQUEST: move from networks -> held
          int item = r.nextInt(itemTypes);
          String tag = (r.nextInt(100) < 20) ? ("t" + item) : "";
          boolean nbtStrict = true;
          int size = 1 + r.nextInt(96);
          int avail = 0;
          for (Network net : nets) avail += netAmount(net, item, tag, nbtStrict);
          Map<String, Integer> got = globalRequest(nets, item, tag, nbtStrict, size);
          int gotCount = 0;
          for (int v : got.values()) gotCount += v;
          if (gotCount != Math.min(size, avail)) {
            fail("request amount wrong: got=" + gotCount + " expected=" + Math.min(size, avail));
          }
          for (var e : got.entrySet()) {
            held.merge(e.getKey(), e.getValue(), Integer::sum);
            if (held.get(e.getKey()) <= 0) held.remove(e.getKey());
          }
        } else if (pick < 90) {
          // INSERT: move from held -> networks
          if (held.isEmpty()) continue;
          List<String> keys = new ArrayList<>(held.keySet());
          String key = keys.get(r.nextInt(keys.size()));
          int have = held.get(key);
          int count = 1 + r.nextInt(have);
          String[] parts = key.split("\\|", -1);
          int item = Integer.parseInt(parts[0]);
          String tag = parts.length > 1 ? parts[1] : "";
          int placed = count - globalInsert(nets, item, tag, count);
          held.put(key, held.get(key) - placed);
          if (held.get(key) <= 0) held.remove(key);
        } else {
          // TIDY a random network in place (repack identical scattered stacks)
          netTidy(nets.get(r.nextInt(nets.size())));
        }
        // INVARIANT: combined totals unchanged (no dupe, no loss)
        Map<String, Integer> t1 = combined(nets, held);
        checks++;
        if (!t0.equals(t1)) {
          fail("dupe/loss detected at trial " + trial + " op " + op + "\n before=" + t0 + "\n after =" + t1);
        }
        // getStacks aggregation must equal sum of per-network stacks
        Map<String, Integer> agg = globalStacks(nets);
        Map<String, Integer> manual = new HashMap<>();
        for (Network net : nets) {
          Map<String, Integer> m = new HashMap<>();
          for (Storage st : net.storages) for (Slot s : st.slots)
            if (s.item >= 0 && s.count > 0) m.merge(s.item + "|" + s.tag, s.count, Integer::sum);
          for (var e : m.entrySet()) manual.merge(e.getKey(), e.getValue(), Integer::sum);
        }
        if (!agg.equals(manual)) fail("getStacks mismatch");
      }
    }
    System.out.println("PASS  trials=" + trials + " invariantChecks=" + checks + " (no dupe, no loss, aggregation exact)");

    // targeted: same item, DIFFERENT NBT tags across two networks, request with NBT ignored (nbtStrict=false).
    // The fix must extract only ONE tag (never mix), and must NOT lose the other tag's items.
    {
      Network a = new Network();
      Storage sa = new Storage(2);
      sa.slots[0].item = 3; sa.slots[0].tag = "x"; sa.slots[0].count = 10;
      a.storages.add(sa);
      Network b = new Network();
      Storage sb = new Storage(2);
      sb.slots[0].item = 3; sb.slots[0].tag = "y"; sb.slots[0].count = 5;
      b.storages.add(sb);
      List<Network> nets = new ArrayList<>(List.of(a, b));
      Map<String, Integer> before = new HashMap<>(netTotals(nets));
      Map<String, Integer> got = globalRequest(nets, 3, "", false, 1000);
      Map<String, Integer> after = new HashMap<>(netTotals(nets));
      int gotCount = 0;
      for (int v : got.values()) gotCount += v;
      // conservation: got + remaining == before
      Map<String, Integer> sum = new HashMap<>(after);
      for (var e : got.entrySet()) sum.merge(e.getKey(), e.getValue(), Integer::sum);
      if (!sum.equals(before)) fail("multi-NBT request lost/duped: before=" + before + " got=" + got + " remain=" + after);
      if (got.size() > 1) fail("multi-NBT request mixed tags into one result: " + got);
      System.out.println("PASS  multi-NBT request conserved (took " + gotCount + " of one tag, other tag untouched): got=" + got + " remain=" + after);
    }

    // targeted: tidy consolidates scattered identical stacks across many chests of ONE network,
    // conserves total, and frees slots.
    {
      Network net = new Network();
      int chests = 10, per = 5;
      for (int c = 0; c < chests; c++) {
        Storage st = new Storage(27);
        for (int k = 0; k < per; k++) {
          st.slots[k].item = 0;
          st.slots[k].tag = "";
          st.slots[k].count = 1; // 5 stacks of 1 -> after tidy should pack to 50 in one slot
        }
        net.storages.add(st);
      }
      int beforeTotal = netAmount(net, 0, "", true);
      int beforeSlots = 0;
      for (Storage st : net.storages) for (Slot s : st.slots) if (s.item == 0 && s.count > 0) beforeSlots++;
      netTidy(net);
      int afterTotal = netAmount(net, 0, "", true);
      int afterSlots = 0;
      for (Storage st : net.storages) for (Slot s : st.slots) if (s.item == 0 && s.count > 0) afterSlots++;
      if (afterTotal != beforeTotal) fail("tidy changed total: " + beforeTotal + " -> " + afterTotal);
      int expectedSlots = (beforeTotal + MAX - 1) / MAX;
      if (afterSlots != expectedSlots) fail("tidy did not consolidate: slots " + beforeSlots + " -> " + afterSlots + " expected " + expectedSlots);
      System.out.println("PASS  tidy consolidates: total " + beforeTotal + " conserved, stacks(slots) " + beforeSlots + " -> " + afterSlots);
    }
  }

  static Map<String, Integer> combined(List<Network> nets, Map<String, Integer> held) {
    Map<String, Integer> m = new HashMap<>(netTotals(nets));
    for (var e : held.entrySet()) m.merge(e.getKey(), e.getValue(), Integer::sum);
    return m;
  }

  static int total(Map<String, Integer> m) {
    int t = 0;
    for (int v : m.values()) t += v;
    return t;
  }

  static void fail(String msg) {
    System.out.println("FAIL " + msg);
    System.exit(1);
  }
}
