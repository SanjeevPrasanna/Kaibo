package kaibo;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

final class Sources extends SimpleFileVisitor<Path> {
    record Location(String status,String path) {}
    private final Path root;
    private final Map<String,List<String>> paths = new HashMap<>();
    Sources(String repo) throws IOException {
        root=repo==null ? null : Path.of(repo);
        if (root!=null && Files.isDirectory(root)) Files.walkFileTree(root,this);
    }
    @Override public FileVisitResult preVisitDirectory(Path dir,BasicFileAttributes attrs) {
        String name=dir.getFileName()==null ? "" : dir.getFileName().toString();
        if (!dir.equals(root) && (name.startsWith(".") || name.equals("node_modules")
            || name.equals("target") && !Files.isDirectory(dir.resolve("generated-sources"))
            || dir.getParent().endsWith("target") && !name.equals("generated-sources"))) return FileVisitResult.SKIP_SUBTREE;
        return FileVisitResult.CONTINUE;
    }
    @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs) {
        String name=file.getFileName().toString();
        if (attrs.isRegularFile() && name.endsWith(".java"))
            paths.computeIfAbsent(name,k->new ArrayList<>()).add(root.relativize(file).toString());
        return FileVisitResult.CONTINUE;
    }
    @Override public FileVisitResult visitFileFailed(Path path,IOException error) { return FileVisitResult.CONTINUE; }
    Location locate(Wire.Method m) {
        if (root==null || m.file()==null || m.file().contains("/")) return new Location("unavailable",null);
        String suffix=m.owner().substring(0,m.owner().lastIndexOf('.')+1).replace('.','/')+m.file();
        var matches=paths.getOrDefault(m.file(),List.of()).stream().filter(p->Path.of(p).endsWith(suffix)).toList();
        return switch (matches.size()) {
            case 0 -> new Location("external",null);
            case 1 -> new Location("exact",matches.get(0));
            default -> new Location("ambiguous",null);
        };
    }
}
