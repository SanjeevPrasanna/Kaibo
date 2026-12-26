package kaibo;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import static kaibo.Wire.*;

/** Reconcile candidate request trees after drain. No clock comparisons are used to infer ownership. */
final class Report {
    static final class Stream {
        Info info;
        final Map<Integer,Method> methods=new HashMap<>();
        final Map<Long,Call> calls=new LinkedHashMap<>();
        long batch, seq, drops, open, gaps;
        boolean closed;
        void add(Batch b) {
            if (b.number()<=batch) return;
            if (b.number()!=batch+1) gaps++;
            batch=b.number(); info=b.info(); open=b.active(); closed=b.closed(); drops=b.drops();
            for (var m:b.methods()) if (m!=null) methods.put(m.id(),m);
            for (var e:b.events()) {
                if (e.seq()!=seq+1) gaps++;
                seq=e.seq();
                if (e.m()!=0) calls.put(e.id(),new Call(this,e));
                else if (calls.containsKey(e.id())) calls.get(e.id()).exit=e;
                else gaps++;
            }
        }
    }
    private static final class Call {
        final Stream stream;
        final Event entry;
        Event exit;
        Call parent;
        String edge;
        boolean kept;
        Call(Stream s,Event e) { stream=s; entry=e; }
        String id() { return stream.info.id()+"."+entry.id(); }
        String kind() {
            String value=Objects.toString(entry.kind(),"");
            return value.startsWith("async:") ? value.substring(6) : value;
        }
        String role() { return stream.info.service(); }
        String key() { return entry.evidence(); }
    }

    final Begin begin;
    final long start=System.currentTimeMillis();
    final Map<String,Stream> streams=new LinkedHashMap<>();
    final Set<String> reasons=new LinkedHashSet<>();
    private final Map<String,List<Call>> sources=new HashMap<>();
    private final Map<String,List<Call>> candidates=new HashMap<>();
    private final List<Call> kept=new ArrayList<>();
    private final Set<String> traceIds=new LinkedHashSet<>();
    private final Set<String> matched=new HashSet<>();

    Report(Begin begin) { this.begin=begin; }

    // Wait only for sends reachable from the launched command. A concurrent unrelated RPC
    // must not hold up this capture simply because a receiver was not instrumented.
    boolean pendingWire() {
        if (!begin.ozone()) return false;
        Map<String,List<String>> branches=new HashMap<>();
        Set<String> received=new HashSet<>(), visited=new HashSet<>();
        var queue=new ArrayDeque<String>();
        queue.add("client");
        for (var stream:streams.values()) {
            for (var c:stream.calls.values()) {
                if (c.key()==null) continue;
                String kind=c.kind();
                if (kind.equals("raft") || kind.startsWith("receive:") || kind.equals("apply")) received.add(target(c));
                if (kind.startsWith("send:") || kind.equals("raft-send") ||
                        kind.equals("raft") && c.key().endsWith("/WRITE")) {
                    Call root=c;
                    while (root.entry.parent()!=0 && stream.calls.containsKey(root.entry.parent()))
                        root=stream.calls.get(root.entry.parent());
                    String key=c.role().equals("CLIENT") ? "client" : target(root);
                    branches.computeIfAbsent(key,k->new ArrayList<>()).add(source(c));
                }
            }
        }
        while (!queue.isEmpty()) {
            String branch=queue.remove();
            if (!visited.add(branch)) continue;
            for (String key:branches.getOrDefault(branch,List.of())) {
                if (!received.contains(key)) return true;
                queue.add(key);
            }
        }
        return false;
    }

    private static String target(Call c) {
        return switch(c.kind()) {
            case "raft" -> "rpc/"+c.key();
            case "apply", "write" -> c.stream.info.id()+"/"+c.key();
            default -> c.key();
        };
    }
    private static String source(Call c) {
        return switch(c.kind()) {
            case "raft-send" -> "rpc/"+c.key();
            case "raft" -> c.stream.info.id()+"/"+c.key();
            default -> c.key();
        };
    }

    private void correlate() {
        Map<Call,List<Call>> children=new IdentityHashMap<>();
        ArrayDeque<Call> todo=new ArrayDeque<>();
        for (var s:streams.values()) {
            for (var c:s.calls.values()) {
                if (c.entry.parent()!=0) {
                    c.parent=s.calls.get(c.entry.parent());
                    if (c.parent!=null) {
                        c.edge=Objects.toString(c.entry.kind(),"").startsWith("async") ? "async" : "direct";
                        children.computeIfAbsent(c.parent,k->new ArrayList<>()).add(c);
                        continue;
                    }
                    reasons.add("Lost parent events in "+c.role());
                }
                if (c.role().equals("CLIENT")) todo.add(c);
                else if (c.key()!=null) candidates.computeIfAbsent(target(c),k->new ArrayList<>()).add(c);
            }
        }
        // Only a reachable send may unlock a receiving subtree, even for nested OM -> SCM -> Ratis calls.
        while (!todo.isEmpty()) {
            Call c=todo.remove();
            if (c.kept) continue;
            c.kept=true;
            kept.add(c);
            todo.addAll(children.getOrDefault(c,List.of()));
            String kind=c.kind();
            if (kind.equals("context") && c.key()!=null) traceIds.add(c.key().split("/")[0]);
            if (kind.startsWith("receive:") && c.key()!=null) matched.add(c.key());
            if (kind.startsWith("send:") || kind.equals("raft-send") || kind.equals("raft")) {
                if (c.key()==null) { reasons.add("Missing wire identity at "+kind); continue; }
                if (kind.startsWith("send:")) traceIds.add(c.key().split("/")[2]);
                String key=source(c);
                var sends=sources.computeIfAbsent(key,k->new ArrayList<>());
                sends.add(c);
                if (sends.size()==1) todo.addAll(candidates.getOrDefault(key,List.of()));
            }
            if (kind.equals("apply") && c.key()!=null) matched.add("apply/"+target(c));
        }
        for (var c:kept) {
            if (c.parent!=null || c.role().equals("CLIENT")) continue;
            var senders=sources.getOrDefault(target(c),List.of());
            if (senders.size()==1 && candidates.get(target(c)).stream().filter(x->x.kind().equals(c.kind())).count()==1) {
                c.parent=senders.get(0);
                c.edge=c.kind().equals("raft") || c.kind().startsWith("receive:") ? "rpc" : "ratis";
            } else reasons.add("Ambiguous "+c.kind()+" identity, retained as independent roots");
            matched.add(target(c));
        }
        for (var item:sources.entrySet()) {
            var c=item.getValue().get(0);
            if (c.kind().equals("raft")) {
                if (c.key().endsWith("/WRITE") && !matched.contains("apply/"+item.getKey()))
                    reasons.add(c.role()+" Ratis write without verified apply");
            } else if (!matched.contains(item.getKey())) {
                String service=c.kind().equals("raft-send") ? "DN Ratis" : c.kind().substring(5);
                reasons.add("No matched "+service+" receiver, check agent and tracing");
            }
        }
    }

    Result save(Finish finish) throws IOException {
        correlate();
        if (kept.isEmpty()) reasons.add("Empty trace");
        if (begin.ozone() && kept.stream().noneMatch(c->c.role().equals("OM")))
            reasons.add("No correlated OM operation");
        if (streams.values().stream().noneMatch(s->s.info.service().equals("CLIENT")))
            reasons.add("Client agent missing");
        var health=new ArrayList<Object>();
        var participants=new LinkedHashSet<String>();
        for (var s:streams.values()) {
            String role=s.info.service();
            long count=s.calls.values().stream().filter(c->c.kept).count();
            long pending=s.calls.values().stream().filter(c->c.kept && c.exit==null).count();
            if (count>0) participants.add(role);
            if (!s.closed) reasons.add(role+" missing flush acknowledgement");
            if (s.drops>0 || s.gaps>0) reasons.add(role+" dropped "+s.drops+" events, "+s.gaps+" sequence gaps");
            if (pending>0) reasons.add(role+" has "+pending+" unfinished invocations");
            if (s.open>pending) reasons.add(role+" outstanding callbacks or candidate operations at shutdown");
            if (!s.info.failures().isEmpty()) reasons.add(role+" hook or instrumentation failures: "+s.info.failures());
            if (begin.ozone() && count>0 && !s.info.tracing().startsWith("enabled"))
                reasons.add(role+" tracing settings not verified");
            health.add(Map.of("agent",s.info,"calls",count,"pending",pending,"drops",s.drops,
                              "gaps",s.gaps,"flushed",s.closed,"batches",s.batch));
        }
        Path base=begin.out()==null ? HOME.resolve("sessions") : Path.of(begin.out());
        Files.createDirectories(base);
        var tmp=Files.createTempDirectory(base,".recording-",PosixFilePermissions.asFileAttribute(
            PosixFilePermissions.fromString("rwx------")));
        var index=new Sources(begin.repo());
        var unknown=new TreeMap<String,Integer>();
        try (var writer=Files.newBufferedWriter(tmp.resolve("events.ndjson"))) {
            for (var s:streams.values()) {
                var used=new HashSet<Integer>();
                for (var c:s.calls.values()) {
                    if (!c.kept) continue;
                    var e=c.entry;
                    String method=s.info.id()+"."+e.m();
                    if (used.add(e.m())) {
                        var m=s.methods.get(e.m());
                        if (m==null) {
                            reasons.add("Missing method metadata");
                            m=new Method(e.m(),"(unavailable)","?", "",null,0,null,null);
                        }
                        var location=index.locate(m);
                        if (m.owner().endsWith(".SCMHADBTransactionBufferImpl") &&
                            (m.name().equals("addToBuffer") || m.name().equals("removeFromBuffer")))
                            reasons.add("SCM shared database flush cannot be attributed to one request");
                        if (m.owner().endsWith(".OzoneManagerDoubleBuffer") && m.name().equals("add"))
                            reasons.add("OM shared batch commit cannot be attributed to one request");
                        if (!location.status().equals("exact")) unknown.merge(location.status(),1,Integer::sum);
                        writer.write(JSON.toJson(Map.of("method",method,"data",m,"location",location)));
                        writer.newLine();
                    }
                    // Both raw event sequences survive pairing. The parent field adds verified inter-agent links.
                    writer.write(JSON.toJson(new Row(c.id(),method,c.parent==null ? null : c.parent.id(),c.edge,
                        e.seq(),e.time(),e.thread(),e.name(),e.kind(),e.evidence(),c.exit==null ? null : c.exit.seq(),
                        c.exit==null ? null : c.exit.time(),c.exit==null ? null : c.exit.error())));
                    writer.newLine();
                }
            }
        }
        var summary=new Summary(VERSION,begin.session(),begin.argv(),begin.repo(),start,finish.code(),
            finish.duration(),participants,traceIds,health,kept.size(),unknown,reasons.isEmpty(),reasons);
        Files.writeString(tmp.resolve("session.json"),JSON.toJson(summary));
        Path dir=Files.move(tmp,base.resolve(begin.session()),StandardCopyOption.ATOMIC_MOVE);
        return new Result(begin.session(),dir.toString(),List.copyOf(reasons));
    }
    record Row(String id,String method,String parent,String edge,long seq,long time,long thread,String name,
               String kind,String evidence,Long exitSeq,Long end,String error) {}
    record Summary(int version,String id,String[] argv,String repo,long start,int code,long duration,
                   Set<String> participants,Set<String> traceIds,List<Object> agents,int calls,
                   Map<String,Integer> unknown,boolean complete,Set<String> reasons) {}
}
