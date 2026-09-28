package com.plant.eam.authz.config;

import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.security.DataScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.iam.api.CurrentUserApi;
import java.lang.reflect.Method;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.Advisor;
import org.springframework.aop.Pointcut;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotatedElementUtils;

/**
 * @DataScope 查询拦截器：以当前用户和单据类型重新计算范围参数。
 */
@Configuration
public class DataScopeInterceptorConfiguration {

    @Bean
    static DefaultAdvisorAutoProxyCreator dataScopeAutoProxyCreator() {
        return new DefaultAdvisorAutoProxyCreator();
    }

    @Bean
    Advisor dataScopeAdvisor(
            ObjectProvider<UserScopeApi> userScopeApi,
            ObjectProvider<CurrentUserApi> currentUserApi) {
        Pointcut pointcut =
                new StaticMethodMatcherPointcut() {
                    @Override
                    public boolean matches(Method method, Class<?> targetClass) {
                        return findAnnotation(method, targetClass) != null;
                    }
                };
        MethodInterceptor advice =
                invocation -> {
                    DataScope dataScope =
                            findAnnotation(invocation.getMethod(), invocation.getThis().getClass());
                    if (dataScope == null) {
                        return invocation.proceed();
                    }
                    Method method = invocation.getMethod();
                    int parameterIndex = scopeFilterIndex(method);
                    if (parameterIndex < 0) {
                        throw new IllegalStateException("@DataScope 方法必须声明 ScopeFilter 参数");
                    }
                    Object[] arguments = invocation.getArguments().clone();
                    arguments[parameterIndex] =
                            userScopeApi
                                    .getObject()
                                    .scopeOf(
                                            currentUserApi.getObject().current().id(),
                                            dataScope.docType(),
                                            dataScope.writeAccess());
                    return ((ProxyMethodInvocation) invocation).invocableClone(arguments).proceed();
                };
        return new DefaultPointcutAdvisor(pointcut, advice);
    }

    private static int scopeFilterIndex(Method method) {
        Class<?>[] types = method.getParameterTypes();
        for (int index = 0; index < types.length; index++) {
            if (types[index] == ScopeFilter.class) {
                return index;
            }
        }
        return -1;
    }

    private static DataScope findAnnotation(Method method, Class<?> targetClass) {
        DataScope annotation = AnnotatedElementUtils.findMergedAnnotation(method, DataScope.class);
        if (annotation != null) {
            return annotation;
        }
        Method specificMethod =
                org.springframework.util.ClassUtils.getMostSpecificMethod(method, targetClass);
        return AnnotatedElementUtils.findMergedAnnotation(specificMethod, DataScope.class);
    }
}
