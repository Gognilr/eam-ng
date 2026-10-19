package com.plant.eam.feature.app;

import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleExtensionDef;
import com.plant.eam.feature.api.DefaultExtension;
import com.plant.eam.feature.api.ExtensionImpl;
import com.plant.eam.feature.api.Extensions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;

@Component
class ExtensionRegistry implements SmartInitializingSingleton {

    private final ListableBeanFactory beanFactory;
    private final ModuleStatusApi moduleStatusApi;
    private final List<EamModule> modules;
    private final Map<Class<?>, Object> defaults = new HashMap<>();
    private final Map<Class<?>, Provider> providers = new HashMap<>();

    ExtensionRegistry(
            ListableBeanFactory beanFactory,
            ModuleStatusApi moduleStatusApi,
            List<EamModule> modules) {
        this.beanFactory = beanFactory;
        this.moduleStatusApi = moduleStatusApi;
        this.modules = modules;
    }

    @Override
    public void afterSingletonsInstantiated() {
        Map<Class<?>, ProviderDefinition> declaredProviders = declaredProviders();
        Map<Class<?>, Object> candidateDefaults = new HashMap<>();
        Map<Class<?>, Provider> candidateImplementations = new HashMap<>();

        for (String beanName : beanFactory.getBeanDefinitionNames()) {
            if (beanFactory.getType(beanName) == null) {
                continue;
            }
            Object bean = beanFactory.getBean(beanName);
            Class<?> targetType = AopUtils.getTargetClass(bean);
            if (AnnotatedElementUtils.hasAnnotation(targetType, DefaultExtension.class)) {
                registerDefaults(bean, targetType, candidateDefaults);
            }

            ExtensionImpl implementation =
                    AnnotatedElementUtils.findMergedAnnotation(targetType, ExtensionImpl.class);
            if (implementation != null) {
                registerProvider(
                        bean,
                        targetType,
                        implementation,
                        declaredProviders,
                        candidateImplementations);
            }
        }

        for (Map.Entry<Class<?>, ProviderDefinition> entry : declaredProviders.entrySet()) {
            Class<?> extensionPoint = entry.getKey();
            if (!candidateDefaults.containsKey(extensionPoint)) {
                throw new IllegalStateException("扩展点缺少默认实现：" + extensionPoint.getName());
            }
            if (!candidateImplementations.containsKey(extensionPoint)) {
                throw new IllegalStateException("模块清单声明的扩展实现未注册：" + extensionPoint.getName());
            }
        }

        defaults.putAll(candidateDefaults);
        providers.putAll(candidateImplementations);
        Extensions.bind(this::resolve);
    }

    Object resolve(Class<?> extensionPoint) {
        Object fallback = defaults.get(extensionPoint);
        if (fallback == null) {
            throw new IllegalStateException("扩展点未登记：" + extensionPoint.getName());
        }
        Provider provider = providers.get(extensionPoint);
        return provider != null && moduleStatusApi.isEnabled(provider.moduleCode())
                ? provider.implementation()
                : fallback;
    }

    private Map<Class<?>, ProviderDefinition> declaredProviders() {
        Map<Class<?>, ProviderDefinition> declared = new HashMap<>();
        for (EamModule module : modules) {
            for (ModuleExtensionDef extension : module.extensions()) {
                if (!extension.extensionPointType().isInterface()) {
                    throw new IllegalStateException(
                            "扩展点必须是接口：" + extension.extensionPointType().getName());
                }
                ProviderDefinition definition =
                        new ProviderDefinition(module.code(), extension.implementationType());
                ProviderDefinition previous =
                        declared.putIfAbsent(extension.extensionPointType(), definition);
                if (previous != null) {
                    throw new IllegalStateException(
                            "扩展点存在多个模块提供方：" + extension.extensionPointType().getName());
                }
            }
        }
        return declared;
    }

    private void registerDefaults(
            Object bean, Class<?> beanType, Map<Class<?>, Object> candidateDefaults) {
        List<Class<?>> extensionPoints = implementedInterfaces(beanType);
        if (extensionPoints.isEmpty()) {
            throw new IllegalStateException("默认扩展实现没有实现接口：" + beanType.getName());
        }
        for (Class<?> extensionPoint : extensionPoints) {
            Object previous = candidateDefaults.putIfAbsent(extensionPoint, bean);
            if (previous != null) {
                throw new IllegalStateException("扩展点存在多个默认实现：" + extensionPoint.getName());
            }
        }
    }

    private void registerProvider(
            Object bean,
            Class<?> beanType,
            ExtensionImpl annotation,
            Map<Class<?>, ProviderDefinition> declared,
            Map<Class<?>, Provider> candidateImplementations) {
        List<Map.Entry<Class<?>, ProviderDefinition>> registrations =
                declared.entrySet().stream()
                        .filter(
                                entry ->
                                        entry.getValue()
                                                .implementationType()
                                                .isAssignableFrom(beanType))
                        .toList();
        if (registrations.size() != 1) {
            throw new IllegalStateException("扩展实现必须且只能登记一次：" + beanType.getName());
        }

        Map.Entry<Class<?>, ProviderDefinition> registration = registrations.getFirst();
        ProviderDefinition definition = registration.getValue();
        if (!definition.moduleCode().equals(annotation.module())) {
            throw new IllegalStateException("扩展实现的模块编码与模块清单不一致：" + beanType.getName());
        }
        if (!registration.getKey().isInstance(bean)) {
            throw new IllegalStateException("扩展实现未实现登记的扩展点：" + beanType.getName());
        }
        Provider previous =
                candidateImplementations.putIfAbsent(
                        registration.getKey(), new Provider(definition.moduleCode(), bean));
        if (previous != null) {
            throw new IllegalStateException("扩展点存在多个提供方：" + registration.getKey().getName());
        }
    }

    private static List<Class<?>> implementedInterfaces(Class<?> type) {
        Set<Class<?>> interfaces = new HashSet<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            collectInterfaces(current.getInterfaces(), interfaces);
        }
        return new ArrayList<>(interfaces);
    }

    private static void collectInterfaces(Class<?>[] candidates, Set<Class<?>> collected) {
        for (Class<?> candidate : candidates) {
            if (collected.add(candidate)) {
                collectInterfaces(candidate.getInterfaces(), collected);
            }
        }
    }

    private record ProviderDefinition(String moduleCode, Class<?> implementationType) {}

    private record Provider(String moduleCode, Object implementation) {}
}
