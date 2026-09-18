import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import java.lang.reflect.Method;
import java.nio.file.*;
import java.util.*;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.*;

/** Export real compiled Controller mappings without starting the monolith or its tasks. */
public class ExportControllerMappings {
    public static void main(String[] args) throws Exception {
        var rows = new ArrayList<Map<String, Object>>();
        var seen = new HashSet<String>();
        var ids = new HashSet<String>();
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        Class<?> security = Class.forName("com.ray.config.MvcConfig");
        Method publicRule = security.getDeclaredMethod("isPublic", String.class, String.class);
        Method optionalRule = security.getDeclaredMethod("isOptionalAuthentication", String.class, String.class);
        publicRule.setAccessible(true);
        optionalRule.setAccessible(true);
        for (var bean : scanner.findCandidateComponents("com.ray.controller")) {
            Class<?> type = Class.forName(bean.getBeanClassName());
            var parent = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
            for (Method method : type.getDeclaredMethods()) {
                var mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
                if (mapping == null) continue;
                var op = AnnotatedElementUtils.findMergedAnnotation(method, Operation.class);
                if (op == null || op.operationId().isBlank() || !ids.add(op.operationId()))
                    throw new IllegalStateException("Missing/duplicate operationId: " + method);
                for (var prefix : paths(parent)) for (var suffix : paths(mapping)) for (var verb : mapping.method()) {
                    String path = (prefix + "/" + suffix).replaceAll("/{2,}", "/").replaceAll("/$", "");
                    if (!seen.add(verb.name() + " " + path)) throw new IllegalStateException("Duplicate route " + path);
                    String samplePath = path.replaceAll("\\{[^}]+}", "1");
                    boolean optional = (boolean) optionalRule.invoke(null, verb.name(), samplePath);
                    boolean anonymous = (boolean) publicRule.invoke(null, verb.name(), samplePath);
                    var row = new TreeMap<String, Object>();
                    row.put("method", verb.name()); row.put("path", path);
                    row.put("operationId", op.operationId()); row.put("summary", op.summary());
                    row.put("controller", type.getSimpleName()); row.put("handler", method.getName());
                    row.put("authentication", optional ? "OPTIONAL_VALID_TOKEN_IF_PRESENT" : anonymous ? "PUBLIC_OR_TICKET" : "REQUIRED");
                    row.put("loginDomain", path.startsWith("/v1/admin/") ? "ADMIN" : path.startsWith("/v1/merchant/") ? "MERCHANT" : "CONSUMER");
                    row.put("status", "未实现"); rows.add(row);
                }
            }
        }
        rows.sort(Comparator.comparing(x -> x.get("path") + " " + x.get("method")));
        var target = Path.of(args[0]); Files.createDirectories(target.getParent());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(target.toFile(), rows);
        System.out.println("Exported " + rows.size() + " actual controller operations; no services started.");
    }
    private static String[] paths(RequestMapping mapping) {
        if (mapping == null) return new String[]{""};
        if (mapping.path().length > 0) return mapping.path();
        if (mapping.value().length > 0) return mapping.value();
        return new String[]{""};
    }
}
