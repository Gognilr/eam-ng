package com.plant.eam.feature.web;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.api.RequiresModule;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
class FeatureModuleStateWebConfiguration implements WebMvcConfigurer {

    private final ModuleStatusApi moduleStatusApi;

    FeatureModuleStateWebConfiguration(ModuleStatusApi moduleStatusApi) {
        this.moduleStatusApi = moduleStatusApi;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new ModuleAvailabilityInterceptor(moduleStatusApi));
    }

    private static final class ModuleAvailabilityInterceptor implements HandlerInterceptor {

        private final ModuleStatusApi moduleStatusApi;

        private ModuleAvailabilityInterceptor(ModuleStatusApi moduleStatusApi) {
            this.moduleStatusApi = moduleStatusApi;
        }

        @Override
        public boolean preHandle(
                HttpServletRequest request, HttpServletResponse response, Object handler) {
            if (!(handler instanceof HandlerMethod method)) {
                return true;
            }
            RequiresModule requirement =
                    AnnotatedElementUtils.findMergedAnnotation(
                            method.getMethod(), RequiresModule.class);
            if (requirement == null) {
                requirement =
                        AnnotatedElementUtils.findMergedAnnotation(
                                method.getBeanType(), RequiresModule.class);
            }
            if (requirement != null && !moduleStatusApi.isEnabled(requirement.value())) {
                throw new BizException(CommonErrors.MODULE_DISABLED);
            }
            return true;
        }
    }
}
