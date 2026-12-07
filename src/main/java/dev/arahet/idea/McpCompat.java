package dev.arahet.idea;

import com.intellij.mcpserver.McpToolCategory;
import com.intellij.mcpserver.McpToolDescriptor;
import com.intellij.mcpserver.McpToolSchema;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.List;

/**
 * Builds the MCP Server's descriptor objects on any IDEA Codewalk supports. Their Kotlin constructors change between
 * releases (2026.3 added displayName/displayDescription), so they are found by shape at run time instead of being
 * linked at compile time: a plugin built against one IDEA still registers its tools in the other. Part of the optional
 * MCP descriptor; nothing outside {@link CodewalkMcpTools} may use it.
 */
final class McpCompat {
    private McpCompat() {}

    private static final String STR = "java.lang.String";
    private static final String ANNOTATIONS = "io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations";

    /** One constructor argument: the parameter's type name and the value passed. */
    record Arg(String type, Object value) {}

    static Arg str(String value) { return new Arg(STR, value); }

    static McpToolCategory category(String shortName, String fullyQualifiedName, String displayName) {
        return construct(McpToolCategory.class,
                // 2026.3: shortName, fullyQualifiedName, isExperimental, alwaysIncluded, displayName?, displayDescription?
                List.of(str(shortName), str(fullyQualifiedName), new Arg("boolean", false), new Arg("boolean", false),
                        str(displayName), str(null)),
                // 2026.2: shortName, fullyQualifiedName, isExperimental, alwaysIncluded
                List.of(str(shortName), str(fullyQualifiedName), new Arg("boolean", false), new Arg("boolean", false)));
    }

    static McpToolDescriptor descriptor(String name, String description, McpToolCategory category,
                                        String fullyQualifiedName, McpToolSchema inputSchema) {
        Arg cat = new Arg(McpToolCategory.class.getName(), category);
        Arg in = new Arg(McpToolSchema.class.getName(), inputSchema);
        Arg out = new Arg(McpToolSchema.class.getName(), null);
        Arg annotations = new Arg(ANNOTATIONS, null);
        return construct(McpToolDescriptor.class,
                // 2026.3: name, title?, description, displayDescription?, category, fqn, input, output?, annotations?
                List.of(str(name), str(null), str(description), str(null), cat, str(fullyQualifiedName), in, out, annotations),
                // 2026.2: name, title?, description, category, fqn, input, output?, annotations?
                List.of(str(name), str(null), str(description), cat, str(fullyQualifiedName), in, out, annotations));
    }

    /** The first shape that matches a public constructor exactly (by parameter type names) is used. */
    @SafeVarargs
    static <T> T construct(Class<T> type, List<Arg>... shapes) {
        for (List<Arg> shape : shapes) {
            for (Constructor<?> c : type.getConstructors()) {
                if (!matches(c, shape)) continue;
                try {
                    return type.cast(c.newInstance(shape.stream().map(Arg::value).toArray()));
                } catch (InvocationTargetException e) {
                    throw new IllegalStateException(type.getSimpleName() + " refused the arguments", e.getCause());
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("cannot construct " + type.getSimpleName(), e);
                }
            }
        }
        throw new IllegalStateException("no known constructor of " + type.getName() + "; this IDEA has "
                + Arrays.toString(type.getConstructors()));
    }

    static boolean matches(Constructor<?> c, List<Arg> shape) {
        Class<?>[] p = c.getParameterTypes();
        if (p.length != shape.size()) return false;
        for (int i = 0; i < p.length; i++) if (!p[i].getName().equals(shape.get(i).type())) return false;
        return true;
    }
}
