package kaibo;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.jar.JarFile;

public final class Agent {
    public static void premain(String args, Instrumentation instrumentation) {
        try {
            var location = Agent.class.getProtectionDomain().getCodeSource().getLocation();
            instrumentation.appendToBootstrapClassLoaderSearch(new JarFile(Path.of(location.toURI()).toFile()));
            // Resolve all hooks and their private, relocated dependencies from the same loader.
            Class.forName("kaibo.Recorder", true, null).getMethod("start", String.class, Instrumentation.class)
                .invoke(null, args, instrumentation);
        } catch (Throwable t) {
            System.err.println("Kaibo agent unavailable: " + (t.getCause() == null ? t : t.getCause()));
        }
    }
}
