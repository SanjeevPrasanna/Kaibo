package kaibo;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.AdviceAdapter;
import static org.objectweb.asm.Opcodes.*;

/** Preserve original verifier frames. The escaping-exception handler only needs the stack throwable. */
final class Weaver implements ClassFileTransformer {
    private static final String HOOK = "kaibo/Recorder";
    private final List<String> includes, excludes;
    Weaver(String include, String exclude) {
        includes = packages(include);
        excludes = packages(exclude);
    }
    private static List<String> packages(String value) {
        return Arrays.stream(value.split(",")).map(String::trim).filter(p -> !p.isEmpty())
            .map(p -> p.replaceAll("[.*]+$", "").replace('.', '/') + "/").toList();
    }

    @Override public byte[] transform(ClassLoader loader, String owner, Class<?> old, ProtectionDomain pd, byte[] bytes) {
        if (loader == null || owner == null || owner.startsWith("kaibo/") || owner.startsWith("java/")
                || owner.startsWith("javax/") || owner.startsWith("jdk/") || owner.startsWith("sun/")
                || owner.startsWith("com/sun/") || owner.startsWith("org/apache/ratis/thirdparty/")
                || includes.stream().noneMatch(owner::startsWith) || excludes.stream().anyMatch(owner::startsWith)) return null;
        try {
            var reader = new ClassReader(bytes);
            var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            String origin = pd == null || pd.getCodeSource() == null || pd.getCodeSource().getLocation() == null
                ? null : pd.getCodeSource().getLocation().getPath();
            String identity = loader.getClass().getName()+"@"+Integer.toHexString(System.identityHashCode(loader));
            reader.accept(new ClassVisitor(ASM9, writer) {
                String file;
                @Override public void visitSource(String source, String debug) {
                    file = source;
                    super.visitSource(source, debug);
                }
                @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    var base = super.visitMethod(access,name,desc,sig,ex);
                    if ((access & (ACC_ABSTRACT | ACC_NATIVE)) != 0) return base;
                    int id = Recorder.nextMethod.incrementAndGet();
                    Ozone.Point point = Ozone.match(owner, name, desc);
                    if (point != null) Recorder.installed(point.type());
                    return new AdviceAdapter(ASM9,base,access,name,desc) {
                        int first;
                        Label begin;
                        @Override public void visitLineNumber(int line, Label label) {
                            if (first == 0 && line > 0) first = line;
                            super.visitLineNumber(line,label);
                        }
                        @Override protected void onMethodEnter() {
                            if (begin != null) throw new IllegalStateException("multiple constructor paths");
                            push(id);
                            if (point == null) {
                                hook("enter", "(I)V");
                            } else {
                                push(point.type());
                                if (point.index()==-1) loadThis();
                                else loadArg(point.index());
                                if (point.extra() == -1) loadThis();
                                else if (point.extra() >= 0) loadArg(point.extra());
                                else visitInsn(ACONST_NULL);
                                hook("boundary","(ILjava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V");
                            }
                            begin = mark();
                        }
                        private void hook(String method, String descriptor) {
                            mv.visitMethodInsn(INVOKESTATIC,HOOK,method,descriptor,false);
                        }
                        @Override protected void onMethodExit(int op) {
                            if (op != ATHROW) {
                                push(id);
                                mv.visitInsn(ACONST_NULL);
                                hook("exit","(ILjava/lang/Throwable;)V");
                            }
                        }
                        @Override public void visitMethodInsn(int op,String target,String method,String descriptor,boolean itf) {
                            // Only one-shot JDK continuation slots. Leave ordinary parameters and task objects intact.
                            if (target.equals("java/util/concurrent/ExecutorService")
                                    && method.equals("submit") && descriptor.startsWith("(Ljava/util/concurrent/Callable;)")) {
                                mv.visitMethodInsn(INVOKESTATIC,"kaibo/Async","wrap",
                                    "(Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Callable;",false);
                            } else if (target.equals("java/util/concurrent/CompletableFuture")
                                    || target.equals("java/util/concurrent/CompletionStage")) {
                                Type[] types = Type.getArgumentTypes(descriptor);
                                int last = types.length-1;
                                boolean executor = last >= 0 && types[last].getDescriptor().equals("Ljava/util/concurrent/Executor;");
                                int slot = executor ? last-1 : last;
                                if (slot >= 0 && Async.supported(types[slot].getDescriptor())) {
                                    if (executor) mv.visitInsn(SWAP);
                                    String t = types[slot].getDescriptor();
                                    String wrapper = method.equals("supplyAsync") || method.equals("runAsync") ? "schedule" : "wrap";
                                    mv.visitMethodInsn(INVOKESTATIC,"kaibo/Async",wrapper,"("+t+")"+t,false);
                                    if (executor) mv.visitInsn(SWAP);
                                }
                            }
                            super.visitMethodInsn(op,target,method,descriptor,itf);
                        }
                        @Override public void visitMaxs(int stack, int locals) {
                            if (begin != null) {
                                Label end = mark();
                                mv.visitTryCatchBlock(begin,end,end,"java/lang/Throwable");
                                mv.visitFrame(F_NEW,0,null,1,new Object[]{"java/lang/Throwable"});
                                mv.visitInsn(DUP);
                                mv.visitLdcInsn(id);
                                mv.visitInsn(SWAP);
                                hook("exit","(ILjava/lang/Throwable;)V");
                                mv.visitInsn(ATHROW);
                                Recorder.methods.put(id,new Wire.Method(id,owner.replace('/','.'),name,desc,file,
                                    first,identity,origin));
                            }
                            super.visitMaxs(stack,locals);
                        }
                    };
                }
            },ClassReader.EXPAND_FRAMES);
            return writer.toByteArray();
        } catch (Throwable t) {
            Recorder.failure(owner+" "+t.getClass().getSimpleName());
            return null;
        }
    }
}
