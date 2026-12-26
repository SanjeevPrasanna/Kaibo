package kaibo;

import java.util.function.*;
import java.util.concurrent.Callable;

/** Capture only the session and the observed submitting call. Never retain the event buffer. */
public final class Async {
    static boolean supported(String desc) {
        return switch (desc) {
            case "Ljava/lang/Runnable;", "Ljava/util/function/Supplier;", "Ljava/util/function/Function;",
                "Ljava/util/function/BiFunction;", "Ljava/util/function/Consumer;", "Ljava/util/function/BiConsumer;" -> true;
            default -> false;
        };
    }
    public static <T> Callable<T> wrap(Callable<T> f) {
        var link = f == null ? null : Recorder.schedule();
        return f == null || link == null ? f : () -> link.call(f);
    }
    public static Runnable schedule(Runnable f) {
        var link = f == null ? null : Recorder.schedule();
        return link == null ? f : () -> link.run(() -> { f.run(); return null; });
    }
    public static <T> Supplier<T> schedule(Supplier<T> f) {
        var link = f == null ? null : Recorder.schedule();
        return link == null ? f : () -> link.run(f);
    }
    public static Runnable wrap(Runnable f) {
        var link = Recorder.link();
        return f == null || link == null ? f : () -> link.run(() -> { f.run(); return null; });
    }
    public static <T> Supplier<T> wrap(Supplier<T> f) {
        var link = Recorder.link();
        return f == null || link == null ? f : () -> link.run(f);
    }
    public static <T,R> Function<T,R> wrap(Function<T,R> f) {
        var link = Recorder.link();
        return f == null || link == null ? f : x -> link.run(() -> f.apply(x));
    }
    public static <A,B,R> BiFunction<A,B,R> wrap(BiFunction<A,B,R> f) {
        var link = Recorder.link();
        return f == null || link == null ? f : (x,y) -> link.run(() -> f.apply(x,y));
    }
    public static <T> Consumer<T> wrap(Consumer<T> f) {
        var link = Recorder.link();
        return f == null || link == null ? f : x -> link.run(() -> { f.accept(x); return null; });
    }
    public static <A,B> BiConsumer<A,B> wrap(BiConsumer<A,B> f) {
        var link = Recorder.link();
        return f == null || link == null ? f : (x,y) -> link.run(() -> { f.accept(x,y); return null; });
    }
}
