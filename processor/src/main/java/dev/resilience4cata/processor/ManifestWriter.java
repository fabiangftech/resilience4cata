package dev.resilience4cata.processor;

import java.util.List;
import java.util.Map;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Types;

/**
 * The manifest of one protected type, written with {@code -Ar4c.manifest=true}: every protected method, its policies
 * outermost first, and the attributes written in the annotations once merged, as JSON. One attribute per line and a
 * fixed order (the methods' as {@link MemberOrder} gives them, the attributes' as the annotation declares them), so
 * that a changed value is a one-line diff. Its fields only grow within 1.x ({@code contract/manifest.txt}).
 */
final class ManifestWriter {

    /** The resource directory, under the class output. */
    static final String DIRECTORY = "META-INF/resilience4cata/manifest/";
    /** Raised only by a new major version: a reader that knows format 1 can read every 1.x manifest. */
    static final int FORMAT = 1;

    /** {@code values}: the merged, written attributes; {@code annotation}: its type, for the declaration order. */
    record Policy(TypeElement annotation, Map<String, AnnotationValue> values) {
    }

    /**
     * {@code signature}: the name and the erased parameter types, {@code call(java.lang.String,int)}.
     * {@code timeBudget}: the {@code @TimeBudget} as written, or null. {@code worstCase}: the longest a call can take
     * with the annotations' values and the built-in defaults ({@code "9.4s"}), or null when nothing bounds it.
     */
    record Method(String signature, List<Policy> policies, String timeBudget, String worstCase) {
    }

    private final Types types;

    ManifestWriter(Types types) {
        this.types = types;
    }

    /** The resource path of {@code binaryName}'s manifest. */
    static String path(String binaryName) {
        return DIRECTORY + binaryName + ".json";
    }

    String json(String type, String generated, List<Method> methods) {
        StringBuilder out = new StringBuilder("{\n");
        out.append("  \"format\": ").append(FORMAT).append(",\n");
        out.append("  \"type\": ").append(string(type)).append(",\n");
        out.append("  \"generated\": ").append(string(generated)).append(",\n");
        out.append("  \"methods\": [");
        for (int m = 0; m < methods.size(); m++) {
            Method method = methods.get(m);
            out.append(m == 0 ? "\n" : ",\n");
            out.append("    {\n");
            out.append("      \"method\": ").append(string(method.signature())).append(",\n");
            if (method.timeBudget() != null) {
                out.append("      \"timeBudget\": ").append(string(method.timeBudget())).append(",\n");
            }
            out.append("      \"worstCase\": ").append(method.worstCase() == null ? "null" : string(method.worstCase()))
                    .append(",\n");
            out.append("      \"policies\": [");
            for (int p = 0; p < method.policies().size(); p++) {
                out.append(p == 0 ? "\n" : ",\n");
                appendPolicy(out, method.policies().get(p));
            }
            out.append(method.policies().isEmpty() ? "]\n" : "\n      ]\n");
            out.append("    }");
        }
        out.append(methods.isEmpty() ? "]\n" : "\n  ]\n");
        out.append("}\n");
        return out.toString();
    }

    private void appendPolicy(StringBuilder out, Policy policy) {
        out.append("        {\n");
        out.append("          \"kind\": ").append(string(policy.annotation().getSimpleName().toString())).append(",\n");
        out.append("          \"attributes\": {");
        boolean first = true;
        for (ExecutableElement attribute : ElementFilter.methodsIn(policy.annotation().getEnclosedElements())) {
            String name = attribute.getSimpleName().toString();
            AnnotationValue value = policy.values().get(name);
            if (value == null) {
                continue;
            }
            out.append(first ? "\n" : ",\n");
            first = false;
            out.append("            ").append(string(name)).append(": ").append(value(value.getValue()));
        }
        out.append(first ? "}\n" : "\n          }\n");
        out.append("        }");
    }

    /** A JSON value: classes by their erased name, enum constants by their name, arrays on one line. */
    private String value(Object value) {
        return switch (value) {
            case String s -> string(s);
            case Character c -> string(c.toString());
            case Boolean b -> b.toString();
            case Number n -> n.toString();
            case VariableElement constant -> string(constant.getSimpleName().toString());
            case TypeMirror type -> string(TypePrinter.erased(types.erasure(type)));
            case List<?> list -> {
                StringBuilder array = new StringBuilder("[");
                for (int i = 0; i < list.size(); i++) {
                    array.append(i == 0 ? "" : ", ").append(value(((AnnotationValue) list.get(i)).getValue()));
                }
                yield array.append(']').toString();
            }
            default -> string(value.toString());
        };
    }

    static String string(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
