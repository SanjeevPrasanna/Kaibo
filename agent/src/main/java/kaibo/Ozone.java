package kaibo;

import java.nio.ByteBuffer;
import java.util.*;
import java.util.regex.Pattern;

/** Version-specific boundaries for the local Ozone 2.4 snapshot and Ratis 3.3.1. */
final class Ozone {
    record Point(String type, int index, int extra) {
        Point(String type, int index) { this(type,index,-2); }
    }
    static Point match(String owner,String name,String desc) {
        if (owner.startsWith("org/apache/hadoop/ozone/om/response/") && name.equals("checkAndUpdateDB"))
            return new Point("dequeue",-1);
        String key = owner.replace("org/apache/hadoop/","")+"."+name;
        return switch (key) {
            case "hdds/tracing/TracingUtil.initialize" -> new Point("config",1);
            case "hdds/tracing/TracingUtil.executeInSpan" -> new Point("context",0);
            case "ozone/om/ratis/OzoneManagerDoubleBuffer.add" -> new Point("enqueue",0);
            case "ozone/om/protocolPB/Hadoop3OmTransport.submitRequest",
                 "ozone/om/protocolPB/GrpcOmTransport.submitRequest" -> new Point("send:OM",0);
            case "ozone/protocolPB/OzoneManagerProtocolServerSideTranslatorPB.submitRequest" -> new Point("receive:OM",1);
            case "hdds/scm/protocolPB/ScmBlockLocationProtocolClientSideTranslatorPB.submitRequest",
                 "hdds/scm/protocolPB/StorageContainerLocationProtocolClientSideTranslatorPB.submitRpcRequest"
                -> new Point("send:SCM",0);
            case "hdds/scm/protocol/ScmBlockLocationProtocolServerSideTranslatorPB.send",
                 "hdds/scm/protocol/StorageContainerLocationProtocolServerSideTranslatorPB.submitRequest"
                -> new Point("receive:SCM",1);
            case "hdds/ratis/ContainerCommandRequestMessage.toMessage" -> new Point("send:DN",0,1);
            case "hdds/scm/XceiverClientGrpc.sendCommandAsync" ->
                desc.contains("DatanodeDetails;") ? new Point("send:DN",0) : null;
            case "ozone/container/common/impl/HddsDispatcher.dispatch" -> new Point("receive:DN",0);
            case "org/apache/ratis/grpc/client/GrpcClientRpc.sendRequestAsync",
                 "org/apache/ratis/grpc/client/GrpcClientRpc.sendRequestAsyncUnordered",
                 "org/apache/ratis/grpc/client/GrpcClientRpc.sendRequest" ->
                desc.startsWith("(Lorg/apache/ratis/protocol/RaftClientRequest;)") ? new Point("raft-send",0) : null;
            case "org/apache/ratis/server/impl/RaftServerProxy.submitClientRequestAsync" -> new Point("raft",0);
            case "org/apache/ratis/util/TaskQueue.submit" ->
                desc.contains("Ljava/util/function/Function;") ? new Point("enqueue",0) : null;
            case "org/apache/ratis/util/TaskQueue.lambda$submit$0" -> new Point("dequeue",0);
            case "ozone/om/ratis/OzoneManagerStateMachine.applyTransaction",
                 "hdds/scm/ha/SCMStateMachine.applyTransaction",
                 "ozone/container/common/transport/server/ratis/ContainerStateMachine.applyTransaction" ->
                desc.startsWith("(Lorg/apache/ratis/statemachine/TransactionContext;)") ? new Point("apply",0,-1) : null;
            case "ozone/container/common/transport/server/ratis/ContainerStateMachine.write" ->
                desc.startsWith("(Lorg/apache/ratis/proto/RaftProtos$LogEntryProto;") ? new Point("write",0,-1) : null;
            default -> null;
        };
    }
    private static final Pattern PARENT = Pattern.compile("(?:^|;)traceparent=00-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}(?:;|$)");
    private static Object read(Object obj, String name) throws ReflectiveOperationException {
        var m = obj.getClass().getMethod(name);
        if (!m.canAccess(obj)) m.trySetAccessible();
        return m.invoke(obj);
    }
    static String evidence(String kind,Object request,Object extra) throws ReflectiveOperationException {
        if (kind.equals("context")) {
            var context=read(request,"getSpanContext");
            if (!Boolean.TRUE.equals(read(context,"isValid"))) return null;
            return read(context,"getTraceId")+"/"+read(context,"getSpanId");
        }
        if (kind.contains(":")) {
            var matcher = PARENT.matcher(extra instanceof String s ? s : (String) read(request,"getTraceID"));
            if (!matcher.find() || matcher.group(1).equals("0".repeat(32)) || matcher.group(2).equals("0".repeat(16))) return null;
            return kind.split(":")[1]+"/"+((Enum<?>)read(request,"getCmdType")).name()+"/"+matcher.group(1)+"/"+matcher.group(2);
        }
        if (kind.startsWith("raft")) {
            return read(read(request,"getRaftGroupId"),"getUuid")+"/"+read(read(request,"getClientId"),"getUuid")
                +"/"+read(request,"getCallId")+"/"+read(read(request,"getType"),"getTypeCase");
        }
        Object entry = kind.equals("apply") ? read(request,"getLogEntry") : request;
        Object log = read(entry,"getStateMachineLogEntry");
        ByteBuffer bytes = ByteBuffer.wrap((byte[])read(read(log,"getClientId"),"toByteArray"));
        if (bytes.remaining()!=16) return null;
        return read(read(extra,"getGroupId"),"getUuid")+"/"+new UUID(bytes.getLong(),bytes.getLong())
            +"/"+read(log,"getCallId")+"/WRITE";
    }
    static String config(Object cfg) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(read(cfg,"isTracingEnabled"))
            && Double.valueOf(0).equals(read(cfg,"getTraceSamplerRatio"))
            && Objects.toString(read(cfg,"getSpanSampling"),"").isBlank() ? "enabled, sampler 0" : "check tracing settings";
    }
}
