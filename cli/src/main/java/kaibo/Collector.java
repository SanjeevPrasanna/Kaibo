package kaibo;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;
import static kaibo.Wire.*;

final class Collector {
    private final String secret=UUID.randomUUID().toString();
    private final String page="/r/"+UUID.randomUUID()+"/";
    private final Map<String,byte[]> ui=loadUi();
    private final Map<String,Info> agents=new LinkedHashMap<>();
    private final Map<String,Long> seen=new HashMap<>();
    private final Set<String> waiting=new HashSet<>();
    private Report report;
    private boolean stopping,finishing;
    private long lastEvent;
    private static final String UUID_PATTERN="[a-f0-9-]{36}";
    private static final Path INDEX=HOME.resolve("index");
    record Status(String page,List<Info> agents,String latest,boolean capturing,long pid) {}

    private static Map<String,byte[]> loadUi() {
        try {
            Map<String,byte[]> files=new HashMap<>();
            try (var in=Collector.class.getResourceAsStream("/ui/index.html")) {
                if (in==null) throw new IOException("Bundled UI missing");
                files.put("index.html",in.readAllBytes());
            }
            var assets=Pattern.compile("assets/[a-zA-Z0-9_-]+\\.(?:css|js)")
                .matcher(new String(files.get("index.html"),UTF_8));
            while (assets.find()) {
                String name=assets.group();
                try (var in=Collector.class.getResourceAsStream("/ui/"+name)) {
                    if (in==null) throw new IOException("Bundled UI asset missing: "+name);
                    files.put(name,in.readAllBytes());
                }
            }
            return Map.copyOf(files);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    static void serve() throws Exception {
        Files.createDirectories(INDEX);
        try (var file=FileChannel.open(HOME.resolve("server.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
             var lock=file.tryLock()) {
            if (lock==null) return;
            Collector collector=new Collector();
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),32);
            server.createContext("/",collector::handle);
            server.setExecutor(Executors.newFixedThreadPool(12));
            server.start();
            replace(HOME.resolve("endpoint"),JSON.toJson(new Endpoint(server.getAddress().getPort(),collector.secret)));
            new CountDownLatch(1).await();
        }
    }
    static void replace(Path path,String content) throws IOException {
        Path tmp=Files.createTempFile(path.getParent(),"write",null);
        Files.writeString(tmp,content);
        Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    private static long now() { return System.nanoTime()/1_000_000; }
    private synchronized Status status() throws IOException {
        seen.entrySet().removeIf(e->now()-e.getValue()>3000);
        agents.keySet().retainAll(seen.keySet());
        var latest=HOME.resolve("latest");
        return new Status(page,List.copyOf(agents.values()),Files.exists(latest)?Files.readString(latest):null,
            report!=null,ProcessHandle.current().pid());
    }
    private synchronized Arm batch(Batch b) {
        var info=b.info();
        boolean client=info.service().equals("CLIENT");
        if (!client) {
            agents.put(info.id(),info);
            seen.put(info.id(),now());
        }
        if (report==null || (client && !report.begin.session().equals(b.session()))
                || (!client && !report.begin.ozone())) return new Arm(null,0,true);
        if (report.begin.session().equals(b.session())) {
            var stream=report.streams.computeIfAbsent(info.id(),k->new Report.Stream());
            stream.add(b);
            waiting.remove(info.id());
            if (!b.events().isEmpty()) lastEvent=now();
            notifyAll();
        }
        return new Arm(report.begin.session(),report.begin.budget(),stopping);
    }
    private synchronized Set<String> begin(Begin b) throws Exception {
        if (!b.session().matches(UUID_PATTERN)) throw new IOException("Invalid capture id");
        if (report!=null) {
            if (finishing || ProcessHandle.of(report.begin.owner()).map(ProcessHandle::isAlive).orElse(false))
                throw new IOException("Another Kaibo capture is already active");
            finish(new Finish(report.begin.session(),-1,System.currentTimeMillis()-report.start));
        }
        report=new Report(b);
        stopping=false;
        waiting.clear();
        if (b.ozone()) {
            long limit=now()+2400;
            do {
                for (Info i:status().agents()) if (!report.streams.containsKey(i.id())) waiting.add(i.id());
                if (waiting.isEmpty() && report.streams.values().stream().anyMatch(s->s.info.service().equals("OM"))) break;
                wait(80);
            } while (now()<limit);
            for (String id:waiting) report.reasons.add("No readiness acknowledgement from "+id);
            if (report.streams.values().stream().noneMatch(s->s.info.service().equals("OM")))
                report.reasons.add("OM agent unavailable before launch");
        }
        return report.reasons;
    }

    private synchronized Result finish(Finish f) throws Exception {
        if (report==null || !report.begin.session().equals(f.session()) || finishing) throw new IOException("No matching capture");
        finishing=true;
        try {
            long deadline=now()+report.begin.drain();
            lastEvent=now();
            long checked=-1;
            boolean pending=false;
            while (now()<deadline) {
                if (now()-lastEvent>=350 && report.streams.values().stream().noneMatch(s->!s.closed && s.open>0)) {
                    if (checked!=lastEvent) {
                        pending=report.pendingWire();
                        checked=lastEvent;
                    }
                    if (!pending) break;
                }
                wait(60);
            }
            if (now()>=deadline) report.reasons.add("Drain timed out");
            stopping=true;
            long flush=now()+1800;
            while (now()<flush && report.streams.values().stream().anyMatch(s->!s.closed)) wait(50);
            var result=report.save(f);
            replace(INDEX.resolve(result.id()),result.path());
            replace(HOME.resolve("latest"),result.id());
            return result;
        } finally { report=null; finishing=false; stopping=false; }
    }

    private static void reply(HttpExchange exchange,int code,String mime,byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type",mime);
        exchange.sendResponseHeaders(code,bytes.length);
        exchange.getResponseBody().write(bytes);
    }
    private static void json(HttpExchange x,Object value) throws IOException {
        reply(x,200,"application/json",JSON.toJson(value).getBytes(UTF_8));
    }
    private void handle(HttpExchange x) throws IOException {
        try (x) {
            var headers=x.getResponseHeaders();
            headers.set("Cache-Control","no-store");
            headers.set("X-Content-Type-Options","nosniff");
            headers.set("Referrer-Policy","no-referrer");
            headers.set("Content-Security-Policy","default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'");
            String path=x.getRequestURI().getRawPath();
            try {
                if (!("127.0.0.1:"+x.getLocalAddress().getPort()).equals(x.getRequestHeaders().getFirst("Host")))
                    throw new IOException("Invalid host");
                if (x.getRequestMethod().equals("POST") && secret.equals(x.getRequestHeaders().getFirst("X-Kaibo"))) {
                    var in=new InputStreamReader(x.getRequestBody(),UTF_8);
                    Object value=switch(path) {
                        case "/status" -> status();
                        case "/begin" -> begin(JSON.fromJson(in,Begin.class));
                        case "/events" -> batch(JSON.fromJson(in,Batch.class));
                        case "/finish" -> finish(JSON.fromJson(in,Finish.class));
                        default -> throw new IOException("Unknown operation");
                    };
                    json(x,value);
                    return;
                }
                if (x.getRequestMethod().equals("GET") && path.startsWith(page)) {
                    String name=path.substring(page.length());
                    if (name.equals("sessions")) {
                        try (var ids=Files.list(INDEX)) {
                            json(x,ids.filter(p->p.getFileName().toString().matches(UUID_PATTERN))
                                .sorted(Comparator.comparingLong((Path p)->p.toFile().lastModified()).reversed())
                                .map(p->p.getFileName().toString()).toList());
                        }
                        return;
                    }
                    if (name.matches(UUID_PATTERN+"/(session.json|events.ndjson)")) {
                        String[] parts=name.split("/");
                        var index=INDEX.resolve(parts[0]);
                        if (Files.isRegularFile(index)) {
                            Path file=Path.of(Files.readString(index)).resolve(parts[1]);
                            if (Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) {
                                headers.set("Content-Type",name.endsWith(".json")?"application/json":"application/x-ndjson");
                                x.sendResponseHeaders(200,Files.size(file));
                                Files.copy(file,x.getResponseBody());
                                return;
                            }
                        }
                    }
                    if (name.isEmpty() || name.matches("assets/[a-zA-Z0-9_-]+\\.(css|js)")) {
                        var bytes=ui.get(name.isEmpty()?"index.html":name);
                        if (bytes!=null) {
                            reply(x,200,name.isEmpty()?"text/html; charset=utf-8":name.endsWith(".js")?"text/javascript":"text/css",bytes);
                            return;
                        }
                    }
                }
                x.sendResponseHeaders(404,-1);
            } catch (Exception e) {
                if (x.getResponseCode()<0) reply(x,409,"text/plain",String.valueOf(e.getMessage()).getBytes(UTF_8));
            }
        }
    }
}
