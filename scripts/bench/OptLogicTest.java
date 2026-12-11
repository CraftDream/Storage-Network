import java.util.*;

/**
 * Headless logic tests for the three optimizations:
 *   (1) GlobalNetwork.getStacks() cache: TTL + invalidate-on-mutation + returns copies (no aliasing).
 *   (2) Load cap: forceLoadAll=false => none forced; cap=N => only most-recently-registered N forced.
 * Models the exact logic added to GlobalNetwork / ConfigRegistry so we can verify it without MC.
 */
public class OptLogicTest {

  static int failures = 0;
  static void check(boolean cond, String msg) {
    if (!cond) { failures++; System.out.println("FAIL " + msg); }
    else System.out.println("ok   " + msg);
  }

  // ---------- (1) cache model ----------
  static final class Stack { String key; int count; Stack(String k,int c){key=k;count=c;} Stack copy(){return new Stack(key,count);} }

  static final class Cached {
    static final long TTL = 250;
    long now = 1000;
    List<Stack> cache = null;
    long at = 0;
    long builds = 0;
    java.util.function.Supplier<List<Stack>> rebuild;

    Cached(java.util.function.Supplier<List<Stack>> r){ this.rebuild = r; }
    List<Stack> get() {
      if (cache != null && (now - at) < TTL) return copyOf(cache);
      List<Stack> r = rebuild.get();
      builds++;
      cache = copyOf(r);
      at = now;
      return r;
    }
    void invalidate(){ cache = null; }
    static List<Stack> copyOf(List<Stack> in){ List<Stack> o=new ArrayList<>(); for(Stack s:in) o.add(s.copy()); return o; }
  }

  public static void main(String[] a) {
    // ===== (1) cache =====
    Map<String,Integer> under = new LinkedHashMap<>();
    under.put("A",10); under.put("B",5);
    Cached c = new Cached(() -> {
      List<Stack> out = new ArrayList<>();
      for (var e : under.entrySet()) if (e.getValue() > 0) out.add(new Stack(e.getKey(), e.getValue()));
      return out;
    });
    List<Stack> r1 = c.get();
    check(sum(r1)==15, "cache first build sums to 15 (builds="+c.builds+")");
    c.now += 100;
    List<Stack> r2 = c.get();
    check(sum(r2)==15 && c.builds==1, "within TTL served from cache (builds stays 1)");

    // mutate the returned list -> must NOT corrupt the cache
    r2.get(0).count = 99999;
    c.now += 100;
    check(sum(c.get())==15, "mutating a returned list does not corrupt the cache");

    // a request changes underlying, then invalidate -> next get reflects it and rebuilds
    under.put("A", 8);
    c.invalidate();
    List<Stack> r3 = c.get();
    check(sum(r3)==13 && c.builds==2, "invalidate -> rebuild reflects change (sum 13, builds=2)");

    // change without invalidate: stale within TTL, fresh after TTL
    under.put("B", 0);
    c.now += 100;
    check(sum(c.get())==13, "no-invalidate within TTL is stale (still 13)");
    c.now += Cached.TTL + 1;
    check(sum(c.get())==8 && c.builds==3, "after TTL it rebuilds fresh (sum 8, builds=3)");

    // ===== (2) load cap model =====
    // forceLoadAll
    check(forced(new String[]{"n0","n1","n2","n3","n4"}, true, -1).size()==5, "forceAll=true, cap=-1 -> all 5 forced");
    check(forced(new String[]{"n0","n1","n2","n3","n4"}, false, -1).size()==0, "forceAll=false -> none forced");
    Set<String> cap2 = forced(new String[]{"n0","n1","n2","n3","n4"}, true, 2);
    check(cap2.equals(Set.of("n3","n4")), "cap=2 -> only most-recent 2 (n3,n4) forced, got "+cap2);
    Set<String> cap10 = forced(new String[]{"n0","n1"}, true, 10);
    check(cap10.size()==2, "cap bigger than count -> all forced");

    System.out.println(failures==0 ? "\nRESULT: ALL PASS" : "\nRESULT: "+failures+" FAILURE(S)");
    if (failures>0) System.exit(1);
  }

  // mirror GlobalNetwork.refreshChunks policy: keep the most-recently-registered `cap` networks
  static Set<String> forced(String[] order, boolean forceAll, int cap) {
    Set<String> out = new HashSet<>();
    if (!forceAll) return out;
    for (int idx = 0; idx < order.length; idx++) {
      if (cap >= 0 && idx < order.length - cap) continue; // beyond cap
      out.add(order[idx]);
    }
    return out;
  }

  static int sum(List<Stack> l){ int t=0; for(Stack s:l) t+=s.count; return t; }
}
