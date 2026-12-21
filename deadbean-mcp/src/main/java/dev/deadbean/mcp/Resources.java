package dev.deadbean.mcp;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.deadbean.DeadBean;
import dev.deadbean.Guides;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.decompile.DecompileException;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.mcp.tools.WorkspaceTools;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;

/** Things a client can read by address: open workspaces, their classes and files, and the guides. */
final class Resources {
    static final String WORKSPACES = "deadbean://workspaces";
    private static final String GUIDE = "deadbean://guide/";
    private static final String WORKSPACE = "deadbean://workspace/";

    private final DeadBean app;

    Resources(DeadBean app) {
        this.app = app;
    }

    /** @param form {@code java} or {@code assembly} */
    static String classUri(Workspace workspace, String form, String className) {
        return WORKSPACE + workspace.id() + "/" + form + "/" + encode(Names.dotted(className));
    }

    static String fileUri(Workspace workspace, String path) {
        return WORKSPACE + workspace.id() + "/file/" + encode(path);
    }

    /** Keeps slashes readable and escapes everything a URI does not allow. */
    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20").replace("%2F", "/").replace("%24", "$");
    }

    JsonObject list() {
        JsonArray list = Json.array(Json.object("uri", WORKSPACES, "name", "workspaces", "title", "Open workspaces",
                "description", "Everything that is open, with its classes and changes", "mimeType", "text/markdown"));
        for (String topic : Guides.topics()) {
            list.add(Json.object("uri", GUIDE + topic, "name", "guide-" + topic, "title", Guides.title(topic), "description", "DeadBean's guide to " + topic, "mimeType", "text/markdown"));
        }
        return Json.object("resources", list);
    }

    JsonObject templates() {
        String about = ". The workspace is a handle such as w1";
        return Json.object("resourceTemplates", Json.array(
                Json.object("uriTemplate", WORKSPACE + "{workspace}/java/{class}", "name", "java", "title", "Decompiled class",
                        "description", "Java source of a class" + about, "mimeType", "text/x-java"),
                Json.object("uriTemplate", WORKSPACE + "{workspace}/assembly/{class}", "name", "assembly", "title", "Disassembled class",
                        "description", "Bytecode of a class in DeadBean's assembly language" + about, "mimeType", "text/plain"),
                Json.object("uriTemplate", WORKSPACE + "{workspace}/file/{+path}", "name", "file", "title", "File",
                        "description", "Any other file of the opened archive" + about)));
    }

    String requireUri(JsonObject params) {
        String uri = Json.textAt(params, "uri");
        if (uri == null) {
            throw new RpcException(RpcException.INVALID_PARAMS, "The request has no uri");
        }
        return uri;
    }

    JsonObject read(JsonObject params, Work work) {
        String uri = requireUri(params);
        if (uri.equals(WORKSPACES)) {
            return contents(uri, "text/markdown", WorkspaceTools.describeAll(app));
        }
        if (uri.startsWith(GUIDE)) {
            String text = Guides.text(uri.substring(GUIDE.length()));
            if (text != null) {
                return contents(uri, "text/markdown", text);
            }
            throw missing(uri);
        }
        String[] part = uri.startsWith(WORKSPACE) ? uri.substring(WORKSPACE.length()).split("/", 3) : new String[0];
        if (part.length < 3) {
            throw missing(uri);
        }
        Workspace workspace;
        try {
            workspace = app.workspace(part[0]);
        } catch (IllegalArgumentException e) {
            throw missing(uri);
        }
        String name = URLDecoder.decode(part[2].replace("+", "%2B"), StandardCharsets.UTF_8);
        if (part[1].equals("file")) {
            Entry entry = workspace.primary().entry(name);
            if (entry == null) {
                throw missing(uri);
            }
            String text = entry instanceof FileEntry file ? file.text() : null;
            return text != null ? contents(uri, "text/plain", text)
                    : Json.object("contents", Json.array(Json.object("uri", uri, "mimeType", "application/octet-stream", "blob", Base64.getEncoder().encodeToString(entry.bytes()))));
        }
        Workspace.Location location = workspace.find(Names.internal(name));
        if (location == null) {
            throw missing(uri);
        }
        try {
            return switch (part[1]) {
                case "java" -> contents(uri, "text/x-java", app.decompilers().decompile(workspace, location.entry().name(), DecompileService.AUTO, work).text());
                case "assembly" -> contents(uri, "text/plain", Disassembler.disassemble(location.entry().node(), Disassembler.Options.DEFAULT, null).text());
                default -> throw missing(uri);
            };
        } catch (DecompileException e) {
            throw new RpcException(RpcException.INTERNAL_ERROR, e.getMessage());
        }
    }

    private static JsonObject contents(String uri, String type, String text) {
        return Json.object("contents", Json.array(Json.object("uri", uri, "mimeType", type, "text", text)));
    }

    private static RpcException missing(String uri) {
        return new RpcException(RpcException.INVALID_PARAMS, "Resource not found: " + uri, Json.object("uri", uri));
    }
}
