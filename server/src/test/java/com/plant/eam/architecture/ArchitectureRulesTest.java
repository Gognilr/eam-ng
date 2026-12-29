package com.plant.eam.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ArchitectureRulesTest {

    private static final String ROOT_PACKAGE = "com.plant.eam";
    private static final Set<String> MODULES =
            Set.of(
                    "common",
                    "iam",
                    "org",
                    "authz",
                    "rule",
                    "lifecycle",
                    "approval",
                    "config",
                    "attr",
                    "file",
                    "imports",
                    "print",
                    "search",
                    "notify",
                    "audit",
                    "feature",
                    "integration",
                    "schedule",
                    "sync",
                    "ops",
                    "asset",
                    "spare",
                    "inspection",
                    "maint",
                    "pm",
                    "permit",
                    "contractor",
                    "hazard",
                    "project",
                    "specialty",
                    "moc",
                    "knowledge",
                    "report",
                    "submission",
                    "demo");

    @Test
    @DisplayName("模块只依赖共享内核或其他模块的 api、spi，并遵守层级方向")
    void moduleAndLayerDependenciesFollowArchitecture() {
        JavaClasses classes =
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages(ROOT_PACKAGE);
        List<String> violations = new ArrayList<>();

        for (JavaClass source : classes) {
            String sourceModule = moduleOf(source.getPackageName());
            if (sourceModule == null) {
                continue;
            }
            for (Dependency dependency : source.getDirectDependenciesFromSelf()) {
                JavaClass target = dependency.getTargetClass();
                String targetModule = moduleOf(target.getPackageName());
                if (targetModule == null) {
                    continue;
                }

                if (!sourceModule.equals(targetModule)
                        && Set.of("permit", "submission", "demo").contains(targetModule)) {
                    violations.add(source.getName() + " 直接依赖可关闭模块或示例 " + target.getName());
                    continue;
                }
                if ("common".equals(sourceModule) && !"common".equals(targetModule)) {
                    violations.add(
                            source.getName() + " depends on non-common module " + target.getName());
                    continue;
                }

                if (!sourceModule.equals(targetModule)
                        && !"common".equals(targetModule)
                        && !isApiOrSpi(target.getPackageName(), targetModule)) {
                    violations.add(
                            source.getName() + " depends on internal type " + target.getName());
                    continue;
                }

                if (sourceModule.equals(targetModule)
                        && violatesLayerDirection(
                                layerOf(source.getPackageName(), sourceModule),
                                layerOf(target.getPackageName(), targetModule))) {
                    violations.add(
                            source.getName() + " violates layer direction to " + target.getName());
                }
            }
        }

        assertThat(violations).as("module and layer dependency violations").isEmpty();
    }

    private static String moduleOf(String packageName) {
        if (!packageName.startsWith(ROOT_PACKAGE + ".")) {
            return null;
        }
        String remainder = packageName.substring((ROOT_PACKAGE + ".").length());
        int separator = remainder.indexOf('.');
        String candidate = separator < 0 ? remainder : remainder.substring(0, separator);
        return MODULES.contains(candidate) ? candidate : null;
    }

    private static String layerOf(String packageName, String module) {
        String modulePrefix = ROOT_PACKAGE + "." + module;
        if (packageName.equals(modulePrefix)) {
            return "";
        }
        String remainder = packageName.substring(modulePrefix.length() + 1);
        int separator = remainder.indexOf('.');
        return separator < 0 ? remainder : remainder.substring(0, separator);
    }

    private static boolean isApiOrSpi(String packageName, String module) {
        String layer = layerOf(packageName, module);
        return "api".equals(layer) || "spi".equals(layer);
    }

    private static boolean violatesLayerDirection(String sourceLayer, String targetLayer) {
        return switch (sourceLayer) {
            case "web" -> Set.of("domain", "infra").contains(targetLayer);
            case "app" -> "web".equals(targetLayer);
            case "domain" -> Set.of("web", "app", "infra").contains(targetLayer);
            case "infra" -> Set.of("web", "app").contains(targetLayer);
            case "api", "spi" -> Set.of("domain", "app", "infra", "web").contains(targetLayer);
            default -> false;
        };
    }
}
