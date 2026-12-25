import inego.zungjunggame.engine.*;
import inego.zungjunggame.practice.PatternCatalog;
import java.nio.file.*;
import java.util.*;
import static inego.zungjunggame.engine.PatternIds.*;
import static inego.zungjunggame.engine.PlayerState.*;

/** Offline only. Every published entry is a concrete scorer witness. */
public final class PracticeCatalogGenerator {
    static final List<String> ids = PatternCatalog.INSTANCE.getALL();
    static final Map<Long, Set<String>> rows = new TreeMap<>();
    static final int[] melds = new int[4], counts = new int[34];
    static final String[] kongs = {null, ONE_KONG, TWO_KONGS, THREE_KONGS, FOUR_KONGS};
    static final String[] hidden = {null, null, TWO_CONCEALED_TRIPLETS, THREE_CONCEALED_TRIPLETS, FOUR_CONCEALED_TRIPLETS};

    static long bit(String id) {
        if (id == null) return 0;
        int index = ids.indexOf(id);
        if (index < 0) throw new IllegalArgumentException(id);
        return 1L << index;
    }

    static long score(PlayerState p, int discard, int win) {
        var score = Scoring.INSTANCE.computeHandScoreDetails(p, 0, 0, false, discard, win);
        long mask = 0;
        for (var c : score.getComponents()) {
            if (!ids.contains(c.getId())) continue;
            mask |= bit(c.getId());
            if (c.getId().equals(VALUE_HONOR_SETS)) {
                for (int n = 2; n <= c.getPoints()/10; n++) mask |= 1L << (ids.size()+n-2);
            }
        }
        return mask;
    }

    // 0..33 are triplet tiles, 34..54 are chow indices plus 34.
    static int base(int m) {
        return m < 34 ? m : (m-34)/7*9 + (m-34)%7;
    }

    static PlayerState hand(int eye, int kong, int open) {
        var p = new PlayerState();
        p.getConcealed()[eye] = 2;
        for (int i = 0; i < 4; i++) {
            int m = melds[i], b = base(m);
            boolean exposed = (open & (1<<i)) != 0, quad = (kong & (1<<i)) != 0;
            if (m < 34) {
                if (exposed || quad) {
                    int state = !quad ? PK_OPEN_PUNG : exposed ? PK_OPEN_KONG : PK_CONCEALED_KONG;
                    p.recordMeldExposure(MELD_SET, b, exposed ? b : -1, exposed ? 3 : -1, state);
                } else p.getConcealed()[b] += 3;
            } else if (exposed) p.recordMeldExposure(MELD_CHOW, m-34, b, 3, PK_NONE);
            else for (int t = b; t <= b+2; t++) p.getConcealed()[t]++;
        }
        return p;
    }

    static boolean full(long mask) {
        var group = rows.get(mask);
        return group != null && group.size() >= 4;
    }

    static void record(long mask, int eye, int kong, int open, int discard) {
        if (mask == 0 || full(mask)) return;
        rows.computeIfAbsent(mask, x -> new LinkedHashSet<>()).add(
            melds[0]+" "+melds[1]+" "+melds[2]+" "+melds[3]+" "+eye+" "+kong+" "+open+" "+discard);
    }

    // The fully exposed decomposition fixes every structural component except
    // concealment and kong tiers. Use that fact only to skip covered subsets.
    // The scorer can prefer a different decomposition when tiles are hidden.
    static void shape(int eye) {
        int safe = 0, trips = 0;
        for (int i = 0; i < 4 && melds[i] < 34; i++) {
            trips++;
            if (counts[melds[i]] == 3) safe |= 1<<i;
        }
        long base = score(hand(eye, 0, 15), -1, eye);
        for (int k = 0; k <= safe; k++) {
            if ((k & safe) != k) continue;
            int n = Integer.bitCount(k);
            long structural = base | bit(kongs[n]);
            // A closed hand dominates an open one with the same concealed tier.
            long closed = structural | bit(CONCEALED_HAND);
            boolean needDraw = !full(closed | bit(hidden[trips]));
            boolean needDiscard = trips > n && (trips < 3 ? needDraw : !full(closed | bit(hidden[trips-1])));
            if (needDraw || needDiscard) {
                var p = hand(eye,k,0);
                if (needDraw) record(score(p,-1,eye),eye,k,0,-1);
                // Breaking the competing consecutive-triplet decomposition with a
                // claimed tile can change which arrangement the scorer chooses.
                if (needDraw && (base & bit(THREE_IDENTICAL_SEQUENCES)) != 0) {
                    for (int t = 0; t < 27; t++) if (p.getConcealed()[t] == 3)
                        record(score(p,t,t),eye,k,0,t);
                }
                if (needDiscard) for (int j = 0; j < trips; j++) {
                    int tile = melds[j];
                    if ((k & (1<<j)) == 0 && counts[tile] == 3)
                        record(score(p,tile,tile),eye,k,0,tile);
                }
            }
            // Include open chows. Exposing additional sets cannot introduce
            // alternative decompositions. Only exact tiers >=2 need witnesses.
            for (int o = 1; o < 16; o++) {
                int concealed = trips - Integer.bitCount(o & ((1<<trips)-1));
                if (concealed < 2 && trips >= 2) continue;
                long desired = structural | bit(hidden[concealed]);
                if (full(desired) || full(desired | bit(CONCEALED_HAND))) continue;
                record(score(hand(eye,k,o),-1,eye),eye,k,o,-1);
            }
        }
    }

    // Suits in first-use order. Dragons and winds are interchangeable
    // within their families. Include the seat wind first to dominate lower minima.
    static void enumerate(int i, int start, int suits, int winds, int dragons) {
        if (i == 4) {
            for (int e = 0; e < 34; e++) {
                if (e >= 27 && e < 31 && e-27 > winds) continue;
                if (e >= 31 && e-31 > dragons) continue;
                if (counts[e] <= 2) shape(e);
            }
            return;
        }
        for (int m = start; m < 55; m++) {
            int b = base(m), s = suits, w = winds, d = dragons;
            if (b < 27) {
                if (b/9 > s) continue;
                s = Math.max(s,b/9+1);
            } else if (b < 31) {
                if (b-27 != w) continue;
                w++;
            } else if (b-31 != d) continue;
            else d++;
            int step = m < 34 ? 0 : 1;
            for (int j = 0; j < 3; j++) counts[b+j*step]++;
            melds[i] = m;
            if (counts[b]<=4 && counts[b+step]<=4 && counts[b+2*step]<=4)
                enumerate(i+1,m+(m<34?1:0),s,w,d);
            for (int j = 0; j < 3; j++) counts[b+j*step]--;
        }
    }

    public static void main(String[] args) throws Exception {
        if (ids.size()+3 > 63) throw new IllegalStateException("Practice mask overflow");
        enumerate(0,0,0,0,0);
        // Maximal irregular domains: simple pure pairs and mixed terminal pairs.
        for (int[] pairs : new int[][]{{1,1,3,3,5,5,7},{0,8,27,28,29,30,31}}) {
            var p = new PlayerState();
            for (int t : pairs) p.getConcealed()[t] += 2;
            rows.put(score(p,-1,pairs[0]), Set.of("pairs"));
        }
        var gates = new PlayerState();
        for (int t : new int[]{0,0,0,1,2,3,4,4,5,6,7,8,8,8}) gates.getConcealed()[t]++;
        rows.put(score(gates,4,4), Set.of("gates"));
        var orphans = new PlayerState();
        for (int t : new int[]{0,0,8,9,17,18,26,27,28,29,30,31,32,33}) orphans.getConcealed()[t]++;
        rows.put(score(orphans,-1,0), Set.of("orphans"));
        var text = new StringBuilder("v1 "+String.join(" ",ids)+"\n");
        var maximal = new StringJoiner(" ");
        for (long mask : rows.keySet()) {
            if (rows.keySet().stream().noneMatch(x -> x != mask && (x & mask) == mask))
                maximal.add(Long.toString(mask));
        }
        text.append(maximal).append("\n");
        rows.forEach((mask, group) -> {
            for (String row : group) text.append(mask).append(" ").append(row).append("\n");
        });
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        for (int i = 2; i < args.length; i++) {
            String source = Files.readString(Path.of(args[i])).replace("\r\n","\n");
            digest.update(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        text.insert(text.indexOf("\n")+1, "# scorer "+HexFormat.of().formatHex(digest.digest())+"\n");
        var path = Path.of(args[0]);
        if ("verify".equals(args[1])) {
            if (!Files.readString(path).replace("\r\n","\n").contentEquals(text))
                throw new IllegalStateException("Stale practice catalog. Run :core:generatePracticeCatalog");
        } else Files.writeString(path,text);
    }
}
