package kaibo;

import java.lang.instrument.Instrumentation;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import static kaibo.Wire.*;

public final class Recorder {
    static final AtomicInteger nextMethod = new AtomicInteger();
    static final Map<Integer,Method> methods = new ConcurrentHashMap<>();
    private static final Set<String> hooks = ConcurrentHashMap.newKeySet();
    private static final Set<String> failures = ConcurrentHashMap.newKeySet();
    private static final String agent = UUID.randomUUID().toString();
    private static final long wall = System.currentTimeMillis(), nano = System.nanoTime();
    private static String role, scope, client;
    private static Thread initial;
    private static volatile String tracing = "not observed";
    private static volatile Capture current;
    private static volatile boolean closing;

    private static final class Capture {
        final String session;
        final int budget;
        final AtomicLong sequence = new AtomicLong(), ids = new AtomicLong(), drops = new AtomicLong(), active = new AtomicLong();
        final BlockingQueue<Event> queue = new ArrayBlockingQueue<>(65536);
        final Set<Integer> sent = new HashSet<>();
        final Map<Object,Long> tasks = Collections.synchronizedMap(new IdentityHashMap<>());
        long number;
        Capture(String session,int budget) { this.session=session; this.budget=budget; }
        synchronized void add(Event e) {
            var event=new Event(sequence.incrementAndGet(),e.id(),e.parent(),e.m(),e.time(),e.thread(),e.name(),
                e.kind(),e.evidence(),e.error());
            if (!queue.offer(event)) drops.incrementAndGet();
        }
    }

    private record Frame(int method,long id) {}
    private static final class State {
        final String session;
        final long submit;
        boolean busy;
        final ArrayDeque<Frame> stack = new ArrayDeque<>();
        State(String session,long submit) { this.session=session; this.submit=submit; }
        long parent() { return stack.isEmpty() ? submit : stack.peek().id(); }
    }
    private static final ThreadLocal<State> local = new ThreadLocal<>();
    record Link(String session,long parent,boolean pending) {
        <T> T call(Callable<T> action) throws Exception {
            var c = current;
            if (c == null || !session.equals(c.session)) return action.call();
            var prior = local.get();
            local.set(new State(session,parent));
            try { return action.call(); }
            finally { local.set(prior); if (pending) c.active.decrementAndGet(); }
        }
        <T> T run(Supplier<T> action) {
            var c = current;
            if (c == null || !session.equals(c.session)) return action.get();
            var prior = local.get();
            local.set(new State(session,parent));
            try { return action.get(); }
            finally { local.set(prior); if (pending) c.active.decrementAndGet(); }
        }
    }
    static Link link() {
        var c = current;
        if (c == null) return null;
        var state = local.get();
        return state != null && !state.busy && state.session.equals(c.session) && state.parent()!=0
            ? new Link(c.session,state.parent(),false) : null;
    }
    static Link schedule() {
        var c=current;
        var link=link();
        if (c==null || link==null || !link.session.equals(c.session)) return null;
        c.active.incrementAndGet();
        return new Link(c.session,link.parent,true);
    }
    static void failure(String issue) {
        if (failures.size()<64) failures.add(issue);
    }
    public static void enter(int method) {
        if (current!=null) boundary(method,null,null,null);
    }
    public static void boundary(int method,String kind,Object request,Object extra) {
        try {
            var c = current;
            if (c == null) {
                if ("config".equals(kind)) tracing=Ozone.config(request);
                return;
            }
            var state = local.get();
            if (state == null || !state.session.equals(c.session)) {
                state = new State(c.session,0);
                local.set(state);
            }
            if (state.busy) return;
            if ("config".equals(kind)) {
                state.busy=true;
                try { tracing=Ozone.config(request); }
                finally { state.busy=false; }
                kind=null;
            }
            long parent = state.parent();
            var thread = Thread.currentThread();
            boolean enqueue="enqueue".equals(kind);
            boolean handoff=false;
            if ("dequeue".equals(kind)) {
                var submission=c.tasks.remove(request);
                if (submission!=null && submission>0) {
                    parent=submission;
                    handoff=true;
                }
                kind=null;
            }
            if (enqueue) kind=null;
            boolean inbound = kind!=null && (kind.startsWith("receive:") || kind.equals("raft")
                || kind.equals("apply") || kind.equals("write"));
            if (parent==0 && thread!=initial && !inbound && state.stack.isEmpty()) return;
            state.busy=true;
            try {
                String evidence = handoff ? "Object identity" : null;
                if (kind!=null) {
                    try { evidence = Ozone.evidence(kind,request,extra); }
                    catch (Throwable t) { failure(kind+" "+t.getClass().getSimpleName()); }
                    if (inbound && parent==0 && evidence==null) return;
                }
                long id = c.ids.incrementAndGet();
                if (id>c.budget) {
                    c.drops.incrementAndGet();
                    // Pair recursive exits even after exhausting the budget.
                    if (!state.stack.isEmpty()) state.stack.push(new Frame(method,0));
                    return;
                }
                if (handoff || state.stack.isEmpty() && parent!=0) {
                    kind = kind == null ? "async" : "async:"+kind;
                    if (evidence==null) evidence="Callback registration";
                }
                state.stack.push(new Frame(method,id));
                if (enqueue && request!=null) {
                    synchronized (c.tasks) {
                        if (c.tasks.containsKey(request)) {
                            c.tasks.put(request,-1L);
                            c.drops.incrementAndGet();
                        } else if (c.tasks.size()<4096) c.tasks.put(request,id);
                        else c.drops.incrementAndGet();
                    }
                }
                c.active.incrementAndGet();
                c.add(new Event(0,id,parent,method,System.nanoTime()-nano,
                    thread.getId(),thread.getName(),kind,evidence,null));
            } finally { state.busy=false; }
        } catch (Throwable ignored) { failure("entry hook"); }
    }
    public static void exit(int method,Throwable thrown) {
        var c = current;
        if (c==null) return;
        try {
            var state = local.get();
            if (state==null || state.busy || !state.session.equals(c.session)
                || state.stack.isEmpty() || state.stack.peek().method()!=method) return;
            state.busy=true;
            try {
                long id = state.stack.pop().id();
                if (id!=0) {
                    c.add(new Event(0,id,0,0,System.nanoTime()-nano,0,null,null,null,
                        thrown==null ? null : thrown.getClass().getName()));
                    c.active.decrementAndGet();
                }
            } finally { state.busy=false; }
        } catch (Throwable ignored) { failure("exit hook"); }
    }
    public static void start(String args, Instrumentation instrumentation) throws Exception {
        role = args == null ? "CLIENT" : args.toUpperCase(Locale.ROOT);
        var include = System.getProperty("kaibo.include",System.getenv().getOrDefault("KAIBO_INCLUDE",DEFAULT));
        var exclude = System.getProperty("kaibo.exclude",System.getenv().getOrDefault("KAIBO_EXCLUDE",""));
        scope = include + (exclude.isEmpty() ? "" : " except "+exclude);
        if (role.equals("CLIENT")) {
            client = System.getenv("KAIBO_SESSION");
            if (client==null) return;
            initial = Thread.currentThread();
            current = new Capture(client,Integer.parseInt(System.getenv("KAIBO_BUDGET")));
        }
        var worker = new Thread(Recorder::pump,"kaibo-events");
        worker.setDaemon(true);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            closing=true;
            try { worker.join(5000); } catch (InterruptedException ignored) { }
        },"kaibo-flush"));
        instrumentation.addTransformer(new Weaver(include,exclude));
        worker.start();
    }
    static void installed(String type) { hooks.add(type); }
    private static Info info() {
        return new Info(agent,ProcessHandle.current().pid(),role,System.getProperty("java.version"),VERSION,
            scope,wall,nano,tracing,Set.copyOf(hooks),Set.copyOf(failures));
    }
    private static void pump() {
        long delay=100;
        Batch batch=null;
        Capture flushing=null;
        while (true) {
            try {
                Capture c = current!=null ? current : flushing;
                if (c==null && closing) return;
                if (closing && c!=null) { current=null; flushing=c; }
                if (batch==null) {
                    var events = new ArrayList<Event>();
                    var dictionary = new ArrayList<Method>();
                    if (c!=null) {
                        c.queue.drainTo(events,2048);
                        for (Event event:events) {
                            if (event.m()!=0 && c.sent.add(event.m())) dictionary.add(methods.get(event.m()));
                        }
                    }
                    batch = new Batch(info(),c==null ? null : c.session,c==null ? 0 : ++c.number,dictionary,events,
                        c==null ? 0 : c.drops.get(),c==null ? 0 : c.active.get()+c.tasks.size(),flushing!=null && c.queue.isEmpty());
                }
                Arm arm=endpoint().post("events",batch,Arm.class,2500);
                boolean done=batch.closed();
                batch=null;
                delay=100;
                if (done || (c!=null && !c.session.equals(arm.session()))) {
                    current=null;
                    flushing=null;
                    if (closing || client!=null) return;
                } else if (arm.stop()) {
                    current=null;
                    flushing=c;
                } else if (c==null && arm.session()!=null && !closing) {
                    current=new Capture(arm.session(),arm.budget());
                    continue;
                }
                if (!closing && flushing==null && (current==null || current.queue.isEmpty())) {
                    Thread.sleep(current==null ? 300 : 45);
                }
            } catch (Throwable t) {
                // Registration can predate service initialization by minutes. Retry actual
                // events unchanged, but refresh idle readiness on every reconnect.
                if (batch!=null && batch.session()==null) batch=null;
                if (closing) {
                    if (batch!=null) System.err.println("Kaibo: flush failed ("+t.getClass().getSimpleName()+")");
                    return;
                }
                try { Thread.sleep(delay); } catch (InterruptedException ignored) { }
                delay=Math.min(1800,delay*2);
            }
        }
    }
}
