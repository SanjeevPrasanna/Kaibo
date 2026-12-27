package kaibo;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import static kaibo.Wire.*;

public final class Main {
    private static final Path AGENT=Path.of(System.getProperty("kaibo.agent","kaibo-agent.jar")).toAbsolutePath();
    private static final Path CONFIG=HOME.resolve("repo");
    private static final String USAGE="""
        kaibo setup --repo PATH
        kaibo doctor
        kaibo run [--out DIR] [--no-command] -- COMMAND [ARGS...]
        kaibo view [--reload] [SESSION-ID]""";
    public static void main(String[] args) {
        try { System.exit(execute(args)); }
        catch (Exception e) { System.err.println("kaibo: "+e.getMessage()); System.exit(1); }
    }
    private static int execute(String[] args) throws Exception {
        Files.createDirectories(HOME,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        if (args.length==0) { System.err.println(USAGE); return 2; }
        switch(args[0]) {
            case "serve" -> Collector.serve();
            case "setup" -> {
                if (args.length!=3 || !args[1].equals("--repo")) throw new IOException(USAGE);
                checkAgent();
                Path repo=Path.of(args[2]).toRealPath();
                Setup.print(repo,AGENT);
                System.out.println("Saving checkout path in "+CONFIG);
                Collector.replace(CONFIG,repo.toString());
                connect();
            }
            case "doctor" -> {
                checkAgent();
                var ep=connect();
                System.out.println("Java "+Runtime.version()+" · agent "+AGENT+" · collector "+ep.url());
                var registered=status(ep).agents();
                for (int i=0;i<30 && registered.stream().filter(a->a.hooks().contains("receive:"+a.service()))
                        .map(Info::service).distinct().count()<3;i++) {
                    Thread.sleep(100);
                    registered=status(ep).agents();
                }
                return Setup.doctor(repo(true),registered) ? 0 : 1;
            }
            case "view" -> {
                int idAt=1;
                if (args.length>1 && args[1].equals("--reload")) { reloadCollector(); idAt=2; }
                if (args.length>idAt+1) throw new IOException(USAGE);
                var ep=connect();
                String id=args.length==idAt ? status(ep).latest() : args[idAt];
                if (id==null || !id.matches("[a-f0-9-]{36}") || !Files.isRegularFile(HOME.resolve("index").resolve(id)))
                    throw new IOException("No saved session with that ID");
                show(ep,id);
            }
            case "run" -> { return run(args); }
            default -> throw new IOException(USAGE);
        }
        return 0;
    }
    private static void checkAgent() throws IOException {
        if (!Files.isRegularFile(AGENT)) throw new IOException("Missing agent, run mvn clean package");
        try (var jar=new JarFile(AGENT.toFile())) {
            if (!"kaibo.Agent".equals(jar.getManifest().getMainAttributes().getValue("Premain-Class"))
                    || jar.getEntry("kaibo/Recorder.class")==null) throw new IOException("Invalid agent JAR");
        }
    }
    private static void reloadCollector() throws Exception {
        Collector.Status current=null;
        try { current=status(endpoint()); } catch (Exception ignored) { }
        if (current!=null && current.capturing()) throw new IOException("Cannot reload collector during a capture");
        Path cli=Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        long pid=current==null?0:current.pid();
        var collectors=ProcessHandle.allProcesses().filter(p->{
            var args=Arrays.asList(p.info().arguments().orElse(new String[0]));
            return (pid==0 || p.pid()==pid) && args.contains(cli.toString()) && args.contains("kaibo.Main") && args.contains("serve")
                && p.info().user().map(System.getProperty("user.name")::equals).orElse(false);
        }).toList();
        if (collectors.size()>1) throw new IOException("Multiple Kaibo collectors found; cannot reload safely");
        if (!collectors.isEmpty()) {
            var process=collectors.get(0);
            if (!process.destroy()) throw new IOException("Could not stop Kaibo collector");
            process.onExit().get(5,TimeUnit.SECONDS);
        }
    }
    private static Path repo(boolean ozone) throws IOException {
        String path=System.getenv("KAIBO_REPO");
        if (path==null && ozone && Files.exists(CONFIG)) path=Files.readString(CONFIG);
        return path==null ? null : Path.of(path).toAbsolutePath().normalize();
    }
    private static Collector.Status status(Endpoint ep) throws IOException {
        return ep.post("status",Map.of(),Collector.Status.class,2000);
    }
    private static Endpoint connect() throws Exception {
        try { var ep=endpoint(); status(ep); return ep; } catch (Exception ignored) { }
        var java=Path.of(System.getProperty("java.home"),"bin","java");
        var server=new ProcessBuilder(java.toString(),"-cp",System.getProperty("java.class.path"),"kaibo.Main","serve")
            .redirectInput(new File("/dev/null")).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(HOME.resolve("server.log").toFile()));
        server.start();
        for(int i=0;i<60;i++) {
            Thread.sleep(80);
            try { var ep=endpoint(); status(ep); return ep; } catch (Exception ignored) { }
        }
        throw new IOException("Collector startup failed, inspect "+HOME.resolve("server.log"));
    }
    private static void show(Endpoint ep,String id) throws IOException {
        String url=ep.url()+status(ep).page()+"#"+id;
        System.err.println("Kaibo report  "+url);
        if ("1".equals(System.getenv("KAIBO_NO_OPEN"))) return;
        try {
            new ProcessBuilder(System.getProperty("os.name").startsWith("Mac")?"open":"xdg-open",url)
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException ignored) { }
    }
    private static final Pattern SENSITIVE=Pattern.compile("(?i).*(password|passwd|secret|token|credential|access[-_.]?key|api[-_.]?key|authorization|bearer).*");
    static String[] safe(String[] command) {
        String[] result=command.clone();
        boolean mask=false;
        for (int i=0;i<result.length;i++) {
            String arg=result[i];
            String key=arg.split("=",2)[0];
            if (mask) { result[i]="[redacted]"; mask=false; }
            else if (SENSITIVE.matcher(key).matches()) {
                if (arg.contains("=")) result[i]=key+"=[redacted]";
                else { result[i]="[redacted]"; mask=true; }
            } else result[i]=arg.replaceAll("(://)[^/\\s@]+@","$1[redacted]@")
                .replaceAll("(?i)([?&][^&=]*(?:token|secret|key|password)[^&=]*=)[^&]*","$1[redacted]");
        }
        return result;
    }
    private static int setting(String name,int value,int max) {
        int n=Integer.parseInt(System.getenv().getOrDefault(name,""+value));
        if (n<1 || n>max) throw new IllegalArgumentException(name+" must be between 1 and "+max);
        return n;
    }
    private static int run(String[] args) throws Exception {
        int i=1;
        String out=null;
        boolean persist=true;
        for (;i<args.length && !args[i].equals("--");i++) {
            if (args[i].equals("--out") && i+1<args.length) {
                var dir=Path.of(args[++i]).toAbsolutePath().normalize();
                Files.createDirectories(dir);
                if (!Files.isWritable(dir)) throw new IOException("Cannot write to "+dir);
                out=dir.toString();
            } else if (args[i].equals("--no-command")) persist=false;
            else throw new IOException(USAGE);
        }
        if (i+1>=args.length) throw new IOException(USAGE);
        String[] command=Arrays.copyOfRange(args,i+1,args.length);
        String[] displayedCommand=command.clone();
        String executable=Path.of(command[0]).getFileName().toString();
        boolean ozone=executable.equals("ozone");
        Path repo=repo(ozone);
        if (ozone && repo==null) System.err.println("kaibo: configure source mapping with setup --repo PATH");
        if (ozone && command[0].equals("ozone")) {
            Path launcher=null;
            for (String dir:System.getenv().getOrDefault("PATH","").split(":",-1)) {
                Path candidate=Path.of(dir.isEmpty()?".":dir).resolve("ozone").toAbsolutePath();
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    launcher=candidate;
                    break;
                }
            }
            if (launcher==null && repo!=null) {
                Path target=repo.resolve("hadoop-ozone/dist/target");
                if (Files.isDirectory(target)) {
                    try (var builds=Files.list(target)) {
                        var candidates=builds.map(d->d.resolve("bin/ozone"))
                            .filter(p->Files.isRegularFile(p) && Files.isExecutable(p)).toList();
                        if (candidates.size()==1) launcher=candidates.get(0);
                    }
                }
            }
            if (launcher!=null) command[0]=launcher.toString();
        }
        checkAgent();
        var ep=connect();
        String session=UUID.randomUUID().toString();
        int budget=setting("KAIBO_BUDGET",500000,2000000), drain=setting("KAIBO_DRAIN_MS",4000,60000);
        var begin=new Begin(session,ProcessHandle.current().pid(),persist?safe(displayedCommand):null,
            repo==null?null:repo.toString(),out,ozone,budget,drain);
        var pb=new ProcessBuilder(command).inheritIO();
        var env=pb.environment();
        env.put("KAIBO_SESSION",session);
        env.put("KAIBO_BUDGET",""+budget);
        String option="-javaagent:"+AGENT+"=CLIENT";
        Path argfile=null;
        if (ozone) {
            if (!option.matches("[-./a-zA-Z0-9_:=]+")) {
                argfile=Files.createTempFile(Path.of("/tmp"),"kaibo-",".args");
                Files.writeString(argfile,"\""+option.replace("\\","\\\\").replace("\"","\\\"")+"\"\n");
                option="@"+argfile;
            }
            env.merge("OZONE_CLIENT_OPTS",option,(a,b)->a+" "+b);
        } else if (executable.equals("java")) pb.command().add(1,option);
        else env.merge("JAVA_TOOL_OPTIONS","\""+option+"\"",(a,b)->a+" "+b);
        try {
            String[] warnings=ep.post("begin",begin,String[].class,8000);
            for (String warning:warnings) System.err.println("kaibo: degraded capture · "+warning);
            long start=System.nanoTime();
            int code=127;
            Thread hook=null;
            try {
                Process p=pb.start();
                hook=new Thread(()->{
                    p.destroy();
                    try {
                        if (!p.waitFor(2,TimeUnit.SECONDS)) p.destroyForcibly();
                        finish(ep,session,p.isAlive()?143:p.exitValue(),start,drain,false);
                    } catch (Exception ignored) { }
                });
                Runtime.getRuntime().addShutdownHook(hook);
                code=p.waitFor();
            } catch (IOException e) { System.err.println("kaibo: "+e.getMessage()); }
            finally {
                // A signal can wake waitFor while the shutdown hook is already finalizing.
                boolean finalizeHere=true;
                if (hook!=null) {
                    try { finalizeHere=Runtime.getRuntime().removeShutdownHook(hook); }
                    catch (IllegalStateException shuttingDown) { finalizeHere=false; }
                }
                if (finalizeHere) finish(ep,session,code,start,drain,true);
            }
            return code;
        } finally { if (argfile!=null) Files.deleteIfExists(argfile); }
    }
    private static void finish(Endpoint ep,String session,int code,long start,int drain,boolean open) {
        try {
            var result=ep.post("finish",new Finish(session,code,(System.nanoTime()-start)/1_000_000),Result.class,drain+30000);
            System.err.println("Kaibo "+(result.reasons().isEmpty()?"complete within scope":"INCOMPLETE")+" · "+result.path());
            for (String issue:result.reasons()) System.err.println("  "+issue);
            if (open) show(ep,session);
        } catch (Exception ex) { System.err.println("Kaibo INCOMPLETE · collector failed: "+ex.getMessage()); }
    }
}
