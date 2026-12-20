package com.oviagent.host.server;

/** JSON-RPC 业务错误（对应 Python {@code ovi_agent.application.RpcFault}）。 */
public class RpcFault extends RuntimeException {

    private final int code;
    private final String rpcMessage;
    private final Object data;

    public RpcFault(int code, String message) {
        this(code, message, null);
    }

    public RpcFault(int code, String message, Object data) {
        super(message);
        this.code = code;
        this.rpcMessage = message;
        this.data = data;
    }

    public int code() {
        return code;
    }

    public String rpcMessage() {
        return rpcMessage;
    }

    public Object data() {
        return data;
    }
}
