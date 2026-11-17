import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.config.OpenApiConfig;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import org.mockito.Mockito;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RestController;

/** Start actual monolith MVC controllers with mocked business dependencies for schema capture only. */
public class ExportOpenApi {
    @Configuration(proxyBeanMethods=false)
    @EnableAutoConfiguration(excludeName={
        "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"})
    @Import(OpenApiConfig.class)
    static class ConfigurationOnly {}

    public static void main(String[] args) throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> controllers = new ArrayList<>();
        Set<Class<?>> dependencies = new LinkedHashSet<>();
        for (var bean : scanner.findCandidateComponents("com.ray.controller")) {
            Class<?> type = Class.forName(bean.getBeanClassName()); controllers.add(type);
            for (var constructor : type.getConstructors()) dependencies.addAll(List.of(constructor.getParameterTypes()));
        }
        SpringApplication app = new SpringApplication(ConfigurationOnly.class);
        app.addInitializers(ctx -> {
            var registry = (org.springframework.beans.factory.support.BeanDefinitionRegistry) ctx.getBeanFactory();
            ctx.getBeanFactory().registerSingleton("baselineRedis", Mockito.mock(org.springframework.data.redis.connection.RedisConnectionFactory.class));
            for (var type : dependencies) ctx.getBeanFactory().registerSingleton("baseline_"+type.getSimpleName(), Mockito.mock(type));
            for (var type : controllers) registry.registerBeanDefinition(type.getSimpleName(), new org.springframework.beans.factory.support.RootBeanDefinition(type));
        });
        try(var context = app.run("--spring.config.location=optional:classpath:/no-baseline-config.yml",
                "--server.address=127.0.0.1", "--server.port=0", "--spring.sql.init.mode=never",
                "--spring.main.banner-mode=off", "--springdoc.swagger-ui.enabled=false", "--logging.level.root=WARN")) {
            int port = ((ServletWebServerApplicationContext) context).getWebServer().getPort();
            var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/v3/api-docs")).build(), HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200) throw new IllegalStateException("OpenAPI HTTP "+response.statusCode());
            var json = new ObjectMapper().readTree(response.body());
            if(!json.has("paths") || !json.has("components")) throw new IllegalStateException("Invalid OpenAPI document");
            Files.writeString(Path.of(args[0]), response.body());
            System.out.println("Captured runtime OpenAPI from current compiled controllers; business dependencies mocked, no database or jobs started.");
        }
    }
}
