import java.util.*;

/**
 * Multi-player conservation stress (headless model).
 *
 * Models the REAL server execution model: the MC server is single-threaded, so "several players at
 * once" is an interleaving of their operations on the SHARED networks — one op fully completes before
 * the next. This test interleaves several simulated players' request/insert/tidy on the same global
 * networks and asserts that, for every item, (sum across all networks) + (sum in all players' hands)
 * is invariant — i.e. no dupe, no loss even with many players sharing the global network.
 *
 * Run: java MultiPlayerConservation.java [trials] [opsPerTrial] [maxNets] [players] [itemTypes]
 */
public class MultiPlayerConservation {

  static final int MAX = 64;

  static final class Slot { int item = -1; String tag = ""; int count = 0; }
  static final class Storage { final Slot[] slots; Storage(int n){ slots=new Slot[n]; for(int i=0;i<n;i++) slots[i]=new Slot(); } }
  static final class Network { final List<Storage> storages = new ArrayList<>(); }

  static int netAmount(Network net, int item, String tag, boolean strict) {
    int t=0; for (Storage st: net.storages) for (Slot s: st.slots)
      if (s.item==item && s.count>0 && (!strict || Objects.equals(s.tag,tag))) t+=s.count; return t;
  }

  // per network request, locking onto the first tag hit (matches NetworkModule)
  static Map<String,Integer> netRequest(Network net, int item, String tag, boolean strict, int size) {
    Map<String,Integer> got=new LinkedHashMap<>(); int taken=0; String lock=null;
    for (Storage st: net.storages) for (Slot s: st.slots) {
      if (taken>=size) break;
      boolean okItem=s.item==item&&s.count>0;
      boolean okTag=(lock!=null)?Objects.equals(s.tag,lock):(!strict||Objects.equals(s.tag,tag));
      if (okItem&&okTag){ int take=Math.min(s.count,size-taken); s.count-=take; taken+=take; got.merge(item+"|"+s.tag,take,Integer::sum); if(lock==null) lock=s.tag; }
    }
    return got;
  }

  static int netInsert(Network net, int item, String tag, int remaining) {
    for (Storage st: net.storages) for (Slot s: st.slots) {
      if (remaining<=0) break;
      if (s.item==item&&Objects.equals(s.tag,tag)&&s.count>0&&s.count<MAX){ int add=Math.min(MAX-s.count,remaining); s.count+=add; remaining-=add; }
    }
    for (Storage st: net.storages) for (Slot s: st.slots) {
      if (remaining<=0) break;
      if (s.item==-1||s.count==0){ int add=Math.min(MAX,remaining); s.item=item; s.tag=tag; s.count=add; remaining-=add; }
    }
    return remaining;
  }

  static Map<String,Integer> globalRequest(List<Network> nets, int item, String tag, boolean strict, int size) {
    Map<String,Integer> got=new LinkedHashMap<>(); int taken=0; String gLock=null;
    for (Network net: nets) { if (taken>=size) break;
      boolean st = strict || gLock!=null; String t=(gLock!=null)?gLock:tag;
      Map<String,Integer> part=netRequest(net,item,t,st,size-taken);
      for (var e: part.entrySet()){ got.merge(e.getKey(),e.getValue(),Integer::sum); taken+=e.getValue(); if(gLock==null) gLock=e.getKey().substring(e.getKey().indexOf('|')+1); }
    }
    return got;
  }

  static int globalInsert(List<Network> nets, int item, String tag, int count) {
    int rem=count; for (Network net: nets){ if(rem<=0) break; rem=netInsert(net,item,tag,rem);} return rem;
  }

  static void tidy(Network net) {
    Map<String,List<Slot>> groups=new LinkedHashMap<>();
    for (Storage st: net.storages) for (Slot s: st.slots) if (s.item>=0&&s.count>0) groups.computeIfAbsent(s.item+"|"+s.tag,k->new ArrayList<>()).add(s);
    for (List<Slot> locs: groups.values()) {
      if (locs.size()<2) continue;
      long total=0; for (Slot s: locs) total+=s.count;
      int gItem=locs.get(0).item; String gTag=locs.get(0).tag;
      int[] desired=new int[locs.size()]; long rem=total;
      for (int i=0;i<locs.size();i++){ desired[i]=(int)Math.min(MAX,rem); rem-=desired[i]; }
      long pool=0;
      for (int i=0;i<locs.size();i++){ Slot s=locs.get(i); if(s.count>desired[i]){ pool+=s.count-desired[i]; s.count=desired[i]; if(s.count==0) s.item=-1; } }
      for (int i=0;i<locs.size();i++){ Slot s=locs.get(i); int need=desired[i]-s.count; if(need>0&&pool>0){ int give=(int)Math.min(need,pool); if(s.count==0){s.item=gItem;s.tag=gTag;} s.count+=give; pool-=give; } }
    }
  }

  static Map<String,Integer> combined(List<Network> nets, List<Map<String,Integer>> hands) {
    Map<String,Integer> m=new HashMap<>();
    for (Network net: nets) for (Storage st: net.storages) for (Slot s: st.slots)
      if (s.item>=0 && s.count>0) m.merge(s.item+"|"+s.tag, s.count, Integer::sum);
    for (Map<String,Integer> h: hands) for (var e: h.entrySet()) m.merge(e.getKey(), e.getValue(), Integer::sum);
    return m;
  }

  public static void main(String[] a) {
    int trials = a.length>0?Integer.parseInt(a[0]):2000;
    int ops    = a.length>1?Integer.parseInt(a[1]):800;
    int maxNets= a.length>2?Integer.parseInt(a[2]):6;
    int players= a.length>3?Integer.parseInt(a[3]):4;
    int items  = a.length>4?Integer.parseInt(a[4]):20;
    System.out.println("MULTIPLAYER STRESS: trials="+trials+" ops="+ops+" maxNets="+maxNets+" players="+players+" items="+items);
    Random r=new Random(99);
    long checks=0, requestOps=0, insertOps=0, tidyOps=0;
    for (int trial=0; trial<trials; trial++) {
      int netCount=1+r.nextInt(maxNets);
      List<Network> nets=new ArrayList<>();
      for (int n=0;n<netCount;n++){ Network net=new Network(); int sc=1+r.nextInt(4);
        for (int s=0;s<sc;s++){ Storage st=new Storage(3+r.nextInt(6));
          for (Slot slot: st.slots) if (r.nextInt(100)<60){ slot.item=r.nextInt(items); slot.tag=(r.nextInt(100)<20)?("t"+slot.item):""; slot.count=1+r.nextInt(MAX); }
          net.storages.add(st); }
        nets.add(net); }
      List<Map<String,Integer>> hands=new ArrayList<>();
      for (int p=0;p<players;p++) hands.add(new HashMap<>());
      Map<String,Integer> t0=combined(nets,hands);
      for (int op=0; op<ops; op++) {
        int who=r.nextInt(players); Map<String,Integer> hand=hands.get(who);
        int pick=r.nextInt(100);
        if (pick<45) { // this player requests from the SHARED network into their hand
          requestOps++;
          int item=r.nextInt(items); String tag=(r.nextInt(100)<20)?("t"+item):"";
          boolean strict=true; int size=1+r.nextInt(96);
          int avail=0; for (Network net: nets) avail+=netAmount(net,item,tag,strict);
          Map<String,Integer> got=globalRequest(nets,item,tag,strict,size);
          int gc=0; for (int v: got.values()) gc+=v;
          if (gc!=Math.min(size,avail)) fail(trial,op,"request amount got="+gc+" exp="+Math.min(size,avail));
          for (var e: got.entrySet()){ hand.merge(e.getKey(),e.getValue(),Integer::sum); if(hand.get(e.getKey())<=0) hand.remove(e.getKey()); }
        } else if (pick<90) { // this player inserts their hand into the SHARED network
          insertOps++;
          if (hand.isEmpty()) continue;
          List<String> keys=new ArrayList<>(hand.keySet()); String key=keys.get(r.nextInt(keys.size()));
          int have=hand.get(key); int count=1+r.nextInt(have);
          String[] parts=key.split("\\|",-1); int item=Integer.parseInt(parts[0]); String tag=parts.length>1?parts[1]:"";
          int placed=count-globalInsert(nets,item,tag,count);
          hand.put(key,hand.get(key)-placed); if(hand.get(key)<=0) hand.remove(key);
        } else { // anyone tidies a shared network (affects all players)
          tidyOps++;
          tidy(nets.get(r.nextInt(nets.size())));
        }
        Map<String,Integer> t1=combined(nets,hands);
        checks++;
        if (!t0.equals(t1)) fail(trial,op,"DUPE/LOSS with "+players+" players sharing networks\n before="+t0+"\n after ="+t1);
      }
    }
    System.out.println("PASS  trials="+trials+" players="+players+" checks="+checks
        +"  (request="+requestOps+" insert="+insertOps+" tidy="+tidyOps+")  no dupe, no loss on shared networks");
  }

  static void fail(int t,int o,String m){ System.out.println("FAIL trial "+t+" op "+o+": "+m); System.exit(1); }
}
