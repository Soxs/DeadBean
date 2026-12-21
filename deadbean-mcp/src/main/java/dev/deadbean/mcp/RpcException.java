package dev.deadbean.mcp;

import com.google.gson.JsonElement;

/** A request that cannot be answered, in JSON-RPC terms. */
final class RpcException extends RuntimeException {
    static final int PARSE_ERROR = -32700;
    static final int INVALID_REQUEST = -32600;
    static final int METHOD_NOT_FOUND = -32601;
    static final int INVALID_PARAMS = -32602;
    static final int INTERNAL_ERROR = -32603;
    static final int HEADER_MISMATCH = -32020;
    static final int UNSUPPORTED_VERSION = -32022;

    final int code;
    final transient JsonElement data;

    RpcException(int code, String message) {
        this(code, message, null);
    }

    RpcException(int code, String message, JsonElement data) {
        super(message, null, false, false);
        this.code = code;
        this.data = data;
    }
}
