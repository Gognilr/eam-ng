import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.configuration.SpringDocSecurityConfiguration;
import org.springdoc.core.configuration.SpringDocSpecPropertiesConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.api.OpenApiWebMvcResource;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockServletContext;
import org.springframework.objenesis.SpringObjenesis;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/** Q-288：开发期Springdoc元数据导出，不启动业务、数据库或网络监听。 */
public class EamOpenApiExport {
    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    @Import({SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class,
            SpringDocSecurityConfiguration.class, SpringDocSpecPropertiesConfiguration.class})
    static class ExportConfiguration {
        // JsonNode 的反射属性没有声明顺序。仅在 Springdoc 生成模型时固定这组键的顺序，
        // 保留实际扫描的全部字段及定义。导出和客户端比对仍使用原始输出字节。
        @org.springframework.context.annotation.Bean
        org.springdoc.core.customizers.OpenApiCustomizer stableJsonNodeProperties() {
            return api -> {
                var schemas = api.getComponents().getSchemas();
                var node = schemas.get("JsonNode");
                if (node != null && node.getProperties() != null) {
                    node.setProperties(new java.util.TreeMap<>(node.getProperties()));
                }
            };
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("必需当前main源码目录与新输出文件");
        Path sources = Path.of(args[0]).toAbsolutePath().normalize();
        Path output = Path.of(args[1]).toAbsolutePath().normalize();
        if (!Files.isDirectory(sources) || Files.exists(output))
            throw new IllegalArgumentException("源码目录或新输出路径无效");
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.getEnvironment().setActiveProfiles("openapi-metadata", "dev");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("metadata-only", Map.of(
                    "springdoc.api-docs.enabled", "true", "springdoc.swagger-ui.enabled", "false",
                    "springdoc.api-docs.path", "/api/v1/openapi.json")));
            context.register(ExportConfiguration.class);
            var scanner = new ClassPathScanningCandidateComponentProvider(false);
            scanner.setEnvironment(context.getEnvironment());
            scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
            var controllers = scanner.findCandidateComponents("com.plant.eam");
            context.addBeanFactoryPostProcessor(factory -> {
                var registry = (org.springframework.beans.factory.support.BeanDefinitionRegistry) factory;
                for (var definition : controllers) {
                    String name = definition.getBeanClassName();
                    String outer = name.split("\\$", 2)[0];
                    if (!Files.isRegularFile(sources.resolve(outer.replace('.', '/') + ".java"))) continue;
                    try {
                        var controller = new RootBeanDefinition(Class.forName(name, false, EamOpenApiExport.class.getClassLoader()));
                        controller.setLazyInit(true);
                        registry.registerBeanDefinition(name, controller);
                    } catch (ClassNotFoundException exception) { throw new IllegalStateException("当前控制器类不可用", exception); }
                }
                var typeHandles = new SpringObjenesis();
                factory.addBeanPostProcessor(new InstantiationAwareBeanPostProcessor() {
                    @Override
                    public Object postProcessBeforeInstantiation(Class<?> type, String beanName) {
                        if (type.getName().startsWith("com.plant.eam.")) {
                            // Springdoc仅需真实Class/注解：无构造器、不注入依赖、不执行任何端点。
                            if (org.springframework.core.annotation.AnnotatedElementUtils.hasAnnotation(type, RestController.class))
                                return typeHandles.newInstance(type);
                            throw new IllegalStateException("契约导出禁止构造业务服务：" + type.getName());
                        }
                        return null;
                    }
                });
            });
            context.refresh();
            var request = new MockHttpServletRequest("GET", "/api/v1/openapi.json");
            request.setScheme("http");
            request.setServerName("127.0.0.1");
            request.setServerPort(8080);
            byte[] bytes = context.getBean(OpenApiWebMvcResource.class)
                    .openapiJson(request, "/api/v1/openapi.json", Locale.ROOT);
            if (bytes.length == 0) throw new IllegalStateException("Springdoc导出为空");
            Files.createDirectories(output.getParent());
            Files.write(output, bytes, java.nio.file.StandardOpenOption.CREATE_NEW);
            System.out.println("当前Springdoc控制器契约已生成；未执行HTTP、权限、数据库或业务验收。");
        }
    }
}