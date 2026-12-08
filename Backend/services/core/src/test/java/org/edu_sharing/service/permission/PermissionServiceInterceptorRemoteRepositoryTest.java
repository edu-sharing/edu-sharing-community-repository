package org.edu_sharing.service.permission;

import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.aopalliance.intercept.MethodInvocation;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.service.nodeservice.NodeServiceInterceptor;
import org.edu_sharing.service.nodeservice.PropertiesInterceptorFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * a remote object accessed via a usage or collection reference without the toolpermission of its repository grants none of
 * its content permissions (only Read of the usage permissions), even if the acl grants more (remote objects are usually
 * readable by everyone)
 */
class PermissionServiceInterceptorRemoteRepositoryTest {
    private static final String NODE = "node";
    private static final String USER = "student";

    private MockedStatic<NodeServiceInterceptor> nodeServiceInterceptorMockedStatic;
    private MockedStatic<PropertiesInterceptorFactory> propertiesInterceptorFactoryMockedStatic;
    private MockedStatic<AuthenticationUtil> authenticationUtilMockedStatic;
    private final PermissionServiceInterceptor interceptor = new PermissionServiceInterceptor();

    @BeforeEach
    void setUp() {
        nodeServiceInterceptorMockedStatic = Mockito.mockStatic(NodeServiceInterceptor.class);
        nodeServiceInterceptorMockedStatic.when(() -> NodeServiceInterceptor.filterRemoteRepositoryRestricted(ArgumentMatchers.any()))
                .thenCallRealMethod();
        nodeServiceInterceptorMockedStatic.when(() -> NodeServiceInterceptor.isRemoteRepositoryRestrictedPermission(ArgumentMatchers.any()))
                .thenCallRealMethod();
        propertiesInterceptorFactoryMockedStatic = Mockito.mockStatic(PropertiesInterceptorFactory.class);
        propertiesInterceptorFactoryMockedStatic.when(PropertiesInterceptorFactory::getNodeServiceInterceptorPermissions).thenReturn(Collections.emptyList());
        authenticationUtilMockedStatic = Mockito.mockStatic(AuthenticationUtil.class);
        authenticationUtilMockedStatic.when(AuthenticationUtil::getFullyAuthenticatedUser).thenReturn(USER);
    }

    @AfterEach
    void tearDown() {
        authenticationUtilMockedStatic.close();
        propertiesInterceptorFactoryMockedStatic.close();
        nodeServiceInterceptorMockedStatic.close();
    }

    private void restricted(boolean restricted) {
        nodeServiceInterceptorMockedStatic.when(() -> NodeServiceInterceptor.isRemoteRepositoryRestricted(NODE)).thenReturn(restricted);
    }

    private static MethodInvocation invocation(String methodName, Object[] arguments, Object result) throws Throwable {
        MethodInvocation invocation = Mockito.mock(MethodInvocation.class);
        Method method = Mockito.mock(Method.class);
        when(method.getName()).thenReturn(methodName);
        when(invocation.getMethod()).thenReturn(method);
        when(invocation.getArguments()).thenReturn(arguments);
        when(invocation.proceed()).thenReturn(result);
        return invocation;
    }

    private static MethodInvocation hasPermission(String permission) throws Throwable {
        // the acl grants everything
        return invocation("hasPermission", new Object[]{"workspace", "SpacesStore", NODE, permission}, true);
    }

    @Test
    void restrictedDeniesContentDespiteAcl() throws Throwable {
        restricted(true);
        assertFalse((boolean) interceptor.invoke(hasPermission(CCConstants.PERMISSION_READ_ALL)));
        assertFalse((boolean) interceptor.invoke(hasPermission(CCConstants.PERMISSION_READ_PREVIEW)));
        assertTrue((boolean) interceptor.invoke(hasPermission(CCConstants.PERMISSION_READ)));
    }

    @Test
    void restrictedKeepsManagementPermissions() throws Throwable {
        // e.g. the owner of a collection may still remove the reference of a remote object
        restricted(true);
        assertTrue((boolean) interceptor.invoke(hasPermission(CCConstants.PERMISSION_WRITE)));
        assertTrue((boolean) interceptor.invoke(hasPermission(CCConstants.PERMISSION_DELETE)));
        assertFalse((boolean) interceptor.invoke(hasPermission(CCConstants.PERMISSION_DOWNLOAD_CONTENT)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void restrictedPermissionsForAuthorityKeepsManagementPermissions() throws Throwable {
        restricted(true);
        MethodInvocation invocation = invocation("getPermissionsForAuthority", new Object[]{NODE, USER},
                List.of(CCConstants.PERMISSION_READ, CCConstants.PERMISSION_WRITE, CCConstants.PERMISSION_DELETE, CCConstants.PERMISSION_READ_ALL));
        assertEquals(List.of(CCConstants.PERMISSION_READ, CCConstants.PERMISSION_WRITE, CCConstants.PERMISSION_DELETE), interceptor.invoke(invocation));
    }

    @Test
    void notRestrictedKeepsAcl() throws Throwable {
        restricted(false);
        assertTrue((boolean) interceptor.invoke(hasPermission(CCConstants.PERMISSION_READ_ALL)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void restrictedHasAllPermissionsKeepsReadOnly() throws Throwable {
        restricted(true);
        String[] requested = {CCConstants.PERMISSION_READ, CCConstants.PERMISSION_READ_ALL, CCConstants.PERMISSION_EMBED};
        MethodInvocation invocation = invocation("hasAllPermissions", new Object[]{"workspace", "SpacesStore", NODE, requested},
                Map.of(CCConstants.PERMISSION_READ, true, CCConstants.PERMISSION_READ_ALL, true, CCConstants.PERMISSION_EMBED, true));
        assertEquals(
                Map.of(CCConstants.PERMISSION_READ, true, CCConstants.PERMISSION_READ_ALL, false, CCConstants.PERMISSION_EMBED, false),
                interceptor.invoke(invocation)
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void restrictedPermissionsForAuthorityKeepsReadOnly() throws Throwable {
        restricted(true);
        MethodInvocation invocation = invocation("getPermissionsForAuthority", new Object[]{NODE, USER},
                List.of(CCConstants.PERMISSION_READ, CCConstants.PERMISSION_READ_ALL, CCConstants.PERMISSION_DOWNLOAD_CONTENT));
        assertEquals(List.of(CCConstants.PERMISSION_READ), interceptor.invoke(invocation));
    }
}
