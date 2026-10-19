package com.plant.eam.authz.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.spi.TrackedEntityScopeProvider;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.api.BizException;
import java.util.*;
import org.junit.jupiter.api.Test;

class SignatureScopeAdapterTest {
    @Test
    void delegatesDomainEntityScopeAndRejectsUnknownOrAmbiguousProviders() {
        var provider = mock(TrackedEntityScopeProvider.class);
        var scopes = mock(DataScopeChecker.class);
        when(provider.entityType()).thenReturn("audit.test");
        var id = UUID.randomUUID();
        new SignatureScopeAdapter(scopes, List.of(provider)).requireEntityRead("audit.test", id);
        verify(provider).requireRead(id);
        assertThatThrownBy(
                        () ->
                                new SignatureScopeAdapter(scopes, List.of())
                                        .requireEntityRead("audit.test", id))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                new SignatureScopeAdapter(scopes, List.of(provider, provider))
                                        .requireEntityRead("audit.test", id))
                .isInstanceOf(BizException.class);
        verifyNoInteractions(scopes);
    }
}
