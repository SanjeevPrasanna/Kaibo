package kaibo;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

final class Setup {
    private static final Map<String,String> JVM=Map.of("OM","org.apache.hadoop.ozone.om.OzoneManagerStarter",
        "SCM","org.apache.hadoop.hdds.scm.server.StorageContainerManagerStarter",
        "DN","org.apache.hadoop.ozone.HddsDatanodeService");
    private static final Map<String,String> CONFIG=Map.of("OM","OzoneManager","SCM","StorageContainerManager","DN","Datanode1");

    private static Path check(Path repo) throws Exception {
        if (repo==null || !Files.isRegularFile(repo.resolve("pom.xml")) || !Files.isDirectory(repo.resolve("hadoop-hdds")))
            throw new IOException("Use kaibo setup --repo /path/to/built/ozone");
        Path dist;
        try (var builds=Files.list(repo.resolve("hadoop-ozone/dist/target"))) {
            var list=builds.filter(d->Files.isExecutable(d.resolve("bin/ozone"))).toList();
            if (list.size()!=1) throw new IOException("Expected one built distribution in hadoop-ozone/dist/target");
            dist=list.get(0);
        }
        if (!Files.readString(dist.resolve("libexec/ozone-functions.sh")).contains("OZONE_CLIENT_OPTS")
            || !Files.readString(dist.resolve("bin/ozone")).contains("ozone_add_client_opts")
            || !Files.isDirectory(dist.resolve("share/ozone/lib"))) throw new IOException("Unrecognized Ozone distribution");
        System.out.println("Ozone launcher "+dist.resolve("bin/ozone"));
        if (!Files.exists(dist.resolve("share/ozone/lib/ratis-server-3.3.1.jar")))
            System.out.println("Warning: adapter checked against Ratis 3.3.1 only");
        return Path.of(System.getenv().getOrDefault("OZONE_CONF_DIR",dist.resolve("etc/hadoop").toString())).resolve("ozone-site.xml");
    }
    private static boolean settings(Path file) throws Exception {
        var factory=DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        var properties=factory.newDocumentBuilder().parse(file.toFile()).getElementsByTagName("property");
        var config=new HashMap<String,String>();
        for (int i=0;i<properties.getLength();i++) {
            Element p=(Element)properties.item(i);
            var name=p.getElementsByTagName("name").item(0);
            var value=p.getElementsByTagName("value").item(0);
            if (name!=null && value!=null) config.put(name.getTextContent().trim(),value.getTextContent().trim());
        }
        boolean ok=Boolean.parseBoolean(config.get("ozone.tracing.enabled"))
            && config.getOrDefault("ozone.tracing.sampler","").matches("0(\\.0+)?")
            && config.getOrDefault("ozone.tracing.span.sampling","").isBlank();
        System.out.println(file+" · "+(ok?"tracing configured":"set ozone.tracing.enabled=true, ozone.tracing.sampler=0 and leave ozone.tracing.span.sampling empty"));
        return ok;
    }
    static void print(Path repo,Path agent) throws Exception {
        var client=check(repo);
        settings(client);
        Path idea=repo.resolve("hadoop-ozone/dev-support/intellij/ozone-site.xml");
        if (Files.isRegularFile(idea)) settings(idea);
        System.out.println("Add one VM option to each existing IntelliJ configuration and restart once:");
        for (String role:List.of("SCM","OM","DN"))
            System.out.println(CONFIG.get(role)+"  \"-javaagent:"+agent+"="+role+"\"");
        System.out.println("""
            Keep existing program parameters and directories. Append to each service's program parameters:
              --set ozone.tracing.enabled=true --set ozone.tracing.sampler=0
            This checkout defaults to three Datanodes. For a local one-Datanode cluster only,
            check SCM safe mode and use --set hdds.scm.safemode.min.datanode=1 on SCM if needed.
            For the client set these properties inside <configuration> in the client file above:
              <property><name>ozone.tracing.enabled</name><value>true</value></property>
              <property><name>ozone.tracing.sampler</name><value>0</value></property>
            Or use a private config directory via OZONE_CONF_DIR. Leave span sampling empty.
            Kaibo appends the client agent to OZONE_CLIENT_OPTS per run. No Ozone files edited.""");
    }
    static boolean doctor(Path repo,List<Wire.Info> agents) throws Exception {
        boolean ok=settings(check(repo));
        for (var role:List.of("SCM","OM","DN")) {
            var registered=agents.stream().filter(i->i.service().equals(role)).toList();
            if (registered.isEmpty()) {
                boolean running=ProcessHandle.allProcesses().anyMatch(p->Arrays.asList(p.info().arguments()
                    .orElse(new String[0])).contains(JVM.get(role)));
                System.out.println(role+(running?" running without a registered agent, check VM option and restart":
                    " missing or not visible, start "+CONFIG.get(role)));
                ok=false;
            }
            for (var info:registered) {
                System.out.println(role+" pid "+info.pid()+" · Java "+info.java()+" · "+info.id()+" · "+info.tracing()+" · installed "+info.hooks());
                var required=new TreeSet<>(Set.of("config","receive:"+role,"apply","raft"));
                if (role.equals("OM")) required.add("send:SCM");
                if (role.equals("DN")) required.add("write");
                required.removeAll(info.hooks());
                if (!info.failures().isEmpty() || !info.tracing().startsWith("enabled") || info.version()!=Wire.VERSION
                    || !required.isEmpty()) {
                    System.out.println("Check startup, tracing and adapter compatibility. Missing hooks "+required+", failures "+info.failures());
                    ok=false;
                }
            }
        }
        return ok;
    }
}
