package dev.arahet.idea;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.mcpserver.McpCallInfoKt;
import com.intellij.mcpserver.McpTool;
import com.intellij.mcpserver.McpToolCallResult;
import com.intellij.mcpserver.McpToolCategory;
import com.intellij.mcpserver.McpToolDescriptor;
import com.intellij.mcpserver.McpToolSchema;
import com.intellij.mcpserver.McpToolsProvider;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import dev.arahet.idea.core.McpArgs;
import dev.arahet.idea.core.McpArgs.Refused;
import kotlin.coroutines.Continuation;
import kotlinx.serialization.json.Json;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Codewalk tools in IDEA's MCP server, so the plugin can be tested in IDEA without the screen; they also let agents
 * drive walks.
 * <ul>
 *   <li>Each tool does what the matching button, link or click does, through the panel's own code.</li>
 *   <li>Never a dialog, never a new consent: a missing consent is reported (Start plays captions only).</li>
 *   <li>Only {@code codewalk_status} and {@code codewalk_walks} work without ⚙ › "Allow control through IDEA's MCP server".</li>
 *   <li>Calls return at once: asynchronous work is "queued"; clients poll {@code codewalk_status}.</li>
 * </ul>
 * Loaded only when the MCP Server plugin is present (optional dependency, META-INF/codewalk-mcp.xml). The panel never
 * refers to this class, so the plugin works without that plugin.
 */
public final class CodewalkMcpTools implements McpToolsProvider {
    private static final Logger LOG = Logger.getInstance(CodewalkMcpTools.class);
    /** Built through {@link McpCompat}: the MCP Server's constructors differ between IDEA versions. */
    private static volatile McpToolCategory category;
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    static final Set<String> NAV = Set.of("play", "pause", "continue", "next", "prev", "next-item", "prev-item", "next-chapter", "prev-chapter", "goto");
    static final String CONTROL_OFF = "control through IDEA's MCP server is off (Codewalk ⚙ settings › Allow control through IDEA's MCP server)";
    static final String NO_PANEL = "open the Codewalk tool window once (View › Tool Windows › Codewalk)";

    /** A tool's work on the EDT: (panel, checked arguments) → result. */
    interface Body { JsonObject run(CodewalkPanel panel, McpArgs args) throws Refused; }

    /** No tools (and one warning in idea.log) if this IDEA's MCP Server API is one Codewalk does not know. */
    @Override public @NotNull List<McpTool> getTools() {
        try {
            return tools();
        } catch (RuntimeException | LinkageError e) {
            if (WARNED.compareAndSet(false, true))
                LOG.warn("Codewalk MCP tools are off: this IDEA's MCP Server API is not one Codewalk knows", e);
            return List.of();
        }
    }

    private static McpToolCategory category() {
        McpToolCategory c = category;
        if (c == null) category = c = McpCompat.category("Codewalk", "dev.arahet.codewalk", "Codewalk");
        return c;
    }

    static List<McpTool> tools() {
        return List.of(
            tool("codewalk_status", "Codewalk: a snapshot of the walk in this project's Codewalk panel (player, editor follow, diagram, quick-answer session, Go deeper session, questions and answers, consents).",
                    false, "{}", Set.of(), (p, a) -> p.mcpStatus()),
            tool("codewalk_walks", "Codewalk: the walks this project's panel offers.", false, "{}", Set.of(), (p, a) -> {
                JsonArray l = new JsonArray();
                for (var e : p.mcpWalks()) {
                    JsonObject w = new JsonObject();
                    w.addProperty("id", e.id()); w.addProperty("title", e.title()); w.addProperty("file", e.file().toString());
                    w.addProperty("playable", e.playable()); w.addProperty("mark", e.toString().replace(e.title(), "").trim());
                    l.add(w);
                }
                JsonObject r = new JsonObject(); r.add("walks", l); return r;
            }),
            tool("codewalk_start", "Codewalk: start a walk of this project (like choosing it and pressing Start). Returns at once (queued); poll codewalk_status for connected/port. Never asks for consent: without an earlier narration consent it plays captions only.",
                    true, "{\"walk\":{\"type\":\"string\",\"description\":\"walk id or title\"}}", Set.of("walk"), (p, a) -> {
                JsonObject r = checked(p.mcpStart(a.str("walk", 200)));
                CodewalkSettings s = CodewalkSettings.get();
                r.addProperty("narration", !s.getState().azureEnabled ? "off (captions only in settings)" : !s.hasConsent("azure") ? "off (no consent)" : "on if a key is set");
                return r;
            }),
            tool("codewalk_stop", "Codewalk: stop the walk (like Stop), cancel a start in progress, or detach from an attached player.",
                    true, "{}", Set.of(), (p, a) -> checked(p.mcpStop())),
            tool("codewalk_attach", "Codewalk: attach to a Codewalk player already running on this computer (queued; poll codewalk_status).", true,
                    "{\"port\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":65535}}", Set.of("port"), (p, a) -> checked(p.mcpAttach(a.port("port")))),
            tool("codewalk_command", "Codewalk: a navigation button: play, pause, continue, next, prev, next-item, prev-item, next-chapter, prev-chapter, or goto a phrase id of the loaded walk.",
                    true, "{\"cmd\":{\"type\":\"string\",\"enum\":[\"play\",\"pause\",\"continue\",\"next\",\"prev\",\"next-item\",\"prev-item\",\"next-chapter\",\"prev-chapter\",\"goto\"]},"
                            + "\"phrase\":{\"type\":\"string\",\"description\":\"phrase id, for goto\"}}", Set.of("cmd"), (p, a) -> {
                String cmd = a.str("cmd", 20);
                if (!NAV.contains(cmd)) throw new Refused("unknown cmd " + cmd);
                String phrase = a.has("phrase") ? a.id("phrase") : null;
                if (phrase != null && !"goto".equals(cmd)) throw new Refused("phrase is only for goto");
                return checked(p.mcpCommand(cmd, phrase));
            }),
            tool("codewalk_ask", "Codewalk: ask a question about the walk (like the Ask box). Returns a ticket at once; the question and its answer appear in codewalk_status.qa with that ticket. Needs an earlier quick-answer consent.",
                    true, "{\"question\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":2000}}", Set.of("question"), (p, a) -> {
                String q = a.str("question", 2000).strip();
                if (q.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) throw new Refused("question has control characters");
                return checked(p.mcpAsk(q));
            }),
            tool("codewalk_go_deeper", "Codewalk: send a question to this project's Go deeper session (like the Go deeper link). Needs a Go deeper session and an earlier Go deeper consent.",
                    true, "{\"qid\":{\"type\":\"string\"}}", Set.of("qid"), (p, a) -> checked(p.mcpGoDeeper(a.id("qid")))),
            tool("codewalk_discuss", "Codewalk: stop and discuss: pauses the walk and leaves a note with the player for a listening coding session. Unlike ✋ Discuss in the panel, it starts no agent and changes nothing.",
                    true, "{\"note\":{\"type\":\"string\",\"maxLength\":2000}}", Set.of(), (p, a) ->
                    checked(p.mcpDiscuss(a.has("note") ? a.str("note", 2000, true) : ""))),
            tool("codewalk_click_part", "Codewalk: a click on a box of the current diagram: opens the code linked to that part (opening=false and the reason in result when nothing opens).",
                    true, "{\"part\":{\"type\":\"string\",\"description\":\"the part's qualified name, e.g. server.playerc\"}}", Set.of("part"), (p, a) -> {
                String part = a.str("part", 200);
                if (part.chars().anyMatch(Character::isISOControl)) throw new Refused("part name has control characters");
                return checked(p.mcpClickPart(part));
            }),
            tool("codewalk_diagram", "Codewalk: show or hide the diagram window (the Diagram window toggle), or fit the diagram.", true,
                    "{\"visible\":{\"type\":\"boolean\"},\"fit\":{\"type\":\"boolean\"}}", Set.of(), (p, a) ->
                    checked(p.mcpDiagram(a.has("visible") ? a.bool("visible") : null, a.has("fit") && a.bool("fit"))))
        );
    }

    private static McpTool tool(String name, String description, boolean control, String props, Set<String> required, Body body) {
        @SuppressWarnings("unchecked")
        Map<String, kotlinx.serialization.json.JsonElement> properties = (Map<String, kotlinx.serialization.json.JsonElement>) (Map<String, ?>)
                (kotlinx.serialization.json.JsonObject) Json.Default.parseToJsonElement(withProjectPath(props));
        McpToolSchema schema = McpToolSchema.Companion.ofPropertiesMap(properties, required, Map.of(), McpToolSchema.DEFAULT_DEFINITIONS_PATH);
        McpToolDescriptor descriptor = McpCompat.descriptor(name, description, category(), "dev.arahet.codewalk." + name, schema);
        return new McpTool() {
            @Override public @NotNull McpToolDescriptor getDescriptor() { return descriptor; }

            /** A suspend function in Kotlin; returning the result directly means it finished without suspending. */
            @Override public Object call(@NotNull kotlinx.serialization.json.JsonObject arguments, @NotNull Continuation<? super McpToolCallResult> continuation) {
                try {
                    McpArgs args = new McpArgs(JsonParser.parseString(arguments.toString()).getAsJsonObject());
                    Project project = project(McpCallInfoKt.getProjectOrNull(continuation.getContext()), args);
                    LOG.info("Codewalk MCP tool " + name + " in " + project.getName());
                    JsonObject result = onEdt(project, control, body, args);
                    return McpToolCallResult.Companion.text(result.toString(), kotlin(result));
                } catch (Refused r) {
                    return McpToolCallResult.Companion.error(r.getMessage(), null);
                } catch (RuntimeException e) {
                    LOG.warn("Codewalk MCP tool " + name + " failed", e);
                    return McpToolCallResult.Companion.error(name + " failed (" + e.getClass().getSimpleName() + "); details in idea.log", null);
                }
            }
        };
    }

    /** Every tool takes an optional projectPath, for clients that name the project. */
    private static String withProjectPath(String props) {
        JsonObject o = JsonParser.parseString(props).getAsJsonObject();
        JsonObject pp = new JsonObject();
        pp.addProperty("type", "string");
        pp.addProperty("description", "optional: the project's folder, if more than one project is open");
        o.add("projectPath", pp);
        return o.toString();
    }

    /** An explicit projectPath wins (review MCP-01 P1); then the call's project; then the only open project with a panel. */
    static Project project(Project fromCall, McpArgs args) throws Refused {
        Project[] open = ProjectManager.getInstance().getOpenProjects();
        if (args.has("projectPath")) {
            Path want;
            try { want = Path.of(args.str("projectPath", 1000)).toAbsolutePath().normalize(); }
            catch (java.nio.file.InvalidPathException e) { throw new Refused("projectPath is not a path"); }
            for (Project p : open)
                if (!p.isDisposed() && p.getBasePath() != null && Path.of(p.getBasePath()).toAbsolutePath().normalize().equals(want)) return p;
            throw new Refused("no open project at " + want);
        }
        if (fromCall != null && !fromCall.isDisposed()) return fromCall;
        if (open.length == 1) return open[0];
        Project withPanel = null;
        for (Project p : open)
            if (p.getUserData(CodewalkPanel.KEY) != null) {
                if (withPanel != null) throw new Refused("several projects are open: pass projectPath");
                withPanel = p;
            }
        if (withPanel == null) throw new Refused("no project with a Codewalk panel: pass projectPath");
        return withPanel;
    }

    /**
     * Runs the tool on the EDT. The control setting, the project and its panel are checked there, right before the work,
     * so a call queued while control was on does not run after it is turned off. A missing panel is an error (the tool
     * window is not opened for the caller).
     */
    private static JsonObject onEdt(Project project, boolean control, Body body, McpArgs args) throws Refused {
        JsonObject[] out = new JsonObject[1];
        Refused[] refused = new Refused[1];
        RuntimeException[] err = new RuntimeException[1];
        ApplicationManager.getApplication().invokeAndWait(() -> {
            try {
                if (project.isDisposed()) throw new Refused("the project was closed");
                if (control && !CodewalkSettings.get().getState().mcpControl) throw new Refused(CONTROL_OFF);
                CodewalkPanel panel = project.getUserData(CodewalkPanel.KEY);
                if (panel == null) throw new Refused(NO_PANEL);
                out[0] = body.run(panel, args);
            } catch (Refused r) { refused[0] = r; }
            catch (RuntimeException e) { err[0] = e; }
        }, ModalityState.any());
        if (refused[0] != null) throw refused[0];
        if (err[0] != null) throw err[0];
        return out[0];
    }

    /** A panel result: {"error": why} becomes a tool error. */
    static JsonObject checked(JsonObject r) throws Refused {
        if (r.has("error")) throw new Refused(r.get("error").isJsonNull() ? "refused" : r.get("error").getAsString());
        return r;
    }

    private static kotlinx.serialization.json.JsonObject kotlin(JsonObject o) {
        return (kotlinx.serialization.json.JsonObject) Json.Default.parseToJsonElement(o.toString());
    }
}
