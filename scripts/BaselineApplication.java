import com.ray.RayRoamlyApplication;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.SpringApplication;

/** Runs the unmodified monolith against explicitly isolated resources, without background jobs. */
public class BaselineApplication {
    public static void main(String[] args) {
        var app = new SpringApplication(RayRoamlyApplication.class);
        app.addInitializers(context -> context.addBeanFactoryPostProcessor(factory -> {
            var registry = (BeanDefinitionRegistry) factory;
            String scheduled = "org.springframework.context.annotation.internalScheduledAnnotationProcessor";
            if (registry.containsBeanDefinition(scheduled)) registry.removeBeanDefinition(scheduled);
        }));
        app.run(args);
    }
}
