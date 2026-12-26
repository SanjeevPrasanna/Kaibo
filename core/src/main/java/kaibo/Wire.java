package kaibo;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** The recorder and collector share this versioned loopback protocol. */
public final class Wire {
    public static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    public static final int VERSION = 1;
    public static final String DEFAULT = "org.apache.hadoop.ozone,org.apache.hadoop.hdds,org.apache.ratis";
    public static final Path HOME = Path.of(System.getenv().getOrDefault("KAIBO_HOME",
        System.getProperty("user.home") + "/.kaibo")).toAbsolutePath();
    public record Endpoint(int port, String token) {
        public String url() { return "http://127.0.0.1:" + port; }
        public <T> T post(String route, Object data, Class<T> type, int timeout) throws IOException {
            byte[] body = JSON.toJson(data).getBytes(UTF_8);
            var conn = (HttpURLConnection) new URL(url()+"/"+route).openConnection(Proxy.NO_PROXY);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(700);
            conn.setReadTimeout(timeout);
            conn.setRequestProperty("X-Kaibo", token);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            try (var out = conn.getOutputStream()) { out.write(body); }
            if (conn.getResponseCode() != 200) {
                try (var err = conn.getErrorStream()) {
                    throw new IOException(err == null ? "Collector unavailable" : new String(err.readAllBytes(), UTF_8));
                }
            }
            try (var input = new InputStreamReader(conn.getInputStream(), UTF_8)) {
                return JSON.fromJson(input, type);
            }
        }
    }
    public static Endpoint endpoint() throws IOException {
        return JSON.fromJson(Files.readString(HOME.resolve("endpoint")), Endpoint.class);
    }

    public record Info(String id, long pid, String service, String java, int version, String scope,
                       long wallMillis, long nano, String tracing, Set<String> hooks, Set<String> failures) {}
    public record Method(int id, String owner, String name, String descriptor, String file, int line,
                         String loader, String origin) {}
    // m = 0 denotes exit. Sequence is local to an agent, as are invocation and thread IDs.
    public record Event(long seq, long id, long parent, int m, long time, long thread, String name,
                        String kind, String evidence, String error) {}
    public record Batch(Info info, String session, long number, List<Method> methods, List<Event> events,
                        long drops, long active, boolean closed) {}
    public record Arm(String session, int budget, boolean stop) {}
    public record Begin(String session, long owner, String[] argv, String repo, String out, boolean ozone,
                        int budget, int drain) {}
    public record Finish(String session, int code, long duration) {}
    public record Result(String id, String path, List<String> reasons) {}
}
