package org.edu_sharing.service.nodeservice;

import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.service.ServiceRegistry;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.StoreRef;
import org.alfresco.service.cmr.security.AccessStatus;
import org.alfresco.service.cmr.security.PermissionService;
import org.edu_sharing.alfresco.repository.server.authentication.Context;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

/**
 * usage based access on nodes with ccm:restricted_access: only Read, the ccm:restricted_access_permissions
 * and the permissions of the requesting user are granted
 */
class NodeServiceInterceptorUsagePermissionsTest {
    private static final String NODE = "node";
    private static final String PARENT = "parent";
    private static final String USER = "student";
    private static final List<String> REQUESTED = List.of(
            CCConstants.PERMISSION_READ,
            CCConstants.PERMISSION_READ_PREVIEW,
            CCConstants.PERMISSION_READ_ALL,
            CCConstants.PERMISSION_DOWNLOAD_CONTENT,
            // not a usage permission, must never be granted
            CCConstants.PERMISSION_WRITE
    );

    private MockedStatic<AlfAppContextGate> alfAppContextGateMockedStatic;
    private MockedStatic<NodeServiceHelper> nodeServiceHelperMockedStatic;
    private MockedStatic<AuthenticationUtil> authenticationUtilMockedStatic;
    private MockedStatic<Context> contextMockedStatic;
    private Context context;
    private PermissionService alfrescoPermissionService;
    private ServiceRegistry previousServiceRegistry;

    @BeforeEach
    void setUp() {
        ServiceRegistry serviceRegistry = Mockito.mock(ServiceRegistry.class);
        ApplicationContext applicationContext = Mockito.mock(ApplicationContext.class);
        when(applicationContext.getBean(ServiceRegistry.SERVICE_REGISTRY)).thenReturn(serviceRegistry);
        alfAppContextGateMockedStatic = Mockito.mockStatic(AlfAppContextGate.class);
        alfAppContextGateMockedStatic.when(AlfAppContextGate::getApplicationContext).thenReturn(applicationContext);

        // the class might already be initialized by another test, so always set the registry explicitly
        previousServiceRegistry = NodeServiceInterceptor.serviceRegistry;
        NodeServiceInterceptor.serviceRegistry = serviceRegistry;
        alfrescoPermissionService = Mockito.mock(PermissionService.class);
        when(serviceRegistry.getPermissionService()).thenReturn(alfrescoPermissionService);
        when(alfrescoPermissionService.hasPermission(ArgumentMatchers.any(), ArgumentMatchers.anyString())).thenReturn(AccessStatus.DENIED);

        nodeServiceHelperMockedStatic = Mockito.mockStatic(NodeServiceHelper.class);
        nodeServiceHelperMockedStatic.when(() -> NodeServiceHelper.getRestrictedAccessSource(ArgumentMatchers.any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        // not restricted by default (mockito would return an empty set for unstubbed calls = restricted without permissions)
        nodeServiceHelperMockedStatic.when(() -> NodeServiceHelper.getRestrictedAccessGrantedPermissions(ArgumentMatchers.any()))
                .thenReturn(null);

        authenticationUtilMockedStatic = Mockito.mockStatic(AuthenticationUtil.class);
        // acl checks as any other user than the ones set up via userHasPermission are denied
        authenticationUtilMockedStatic.when(() -> AuthenticationUtil.runAs(ArgumentMatchers.any(), ArgumentMatchers.anyString()))
                .thenReturn(false);
        authenticationUtilMockedStatic.when(AuthenticationUtil::getFullyAuthenticatedUser).thenReturn(CCConstants.PROXY_USER);

        context = Mockito.mock(Context.class);
        contextMockedStatic = Mockito.mockStatic(Context.class);
        contextMockedStatic.when(Context::getCurrentInstance).thenReturn(context);
    }

    @AfterEach
    void tearDown() {
        contextMockedStatic.close();
        NodeServiceInterceptor.serviceRegistry = previousServiceRegistry;
        authenticationUtilMockedStatic.close();
        nodeServiceHelperMockedStatic.close();
        alfAppContextGateMockedStatic.close();
    }

    private static NodeRef ref(String nodeId) {
        return new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
    }

    private void restrict(String nodeId, Set<String> grantedPermissions) {
        nodeServiceHelperMockedStatic.when(() -> NodeServiceHelper.getRestrictedAccessGrantedPermissions(ref(nodeId)))
                .thenReturn(grantedPermissions);
    }

    /**
     * the (signed) user of the lms access, as stored in the session by the ContextManagementFilter
     */
    private void requestingAppUser(String user) {
        when(context.getSingleUseNodeUser()).thenReturn(user);
    }

    /**
     * the acl check is only executed when running as the given user, for any other user it is denied
     */
    private void userHasPermission(String user, String nodeId, String permission) {
        when(alfrescoPermissionService.hasPermission(ref(nodeId), permission)).thenReturn(AccessStatus.ALLOWED);
        authenticationUtilMockedStatic.when(() -> AuthenticationUtil.runAs(ArgumentMatchers.any(), ArgumentMatchers.eq(user)))
                .thenAnswer(invocation -> ((AuthenticationUtil.RunAsWork<?>) invocation.getArgument(0)).doWork());
    }

    @Test
    void notRestrictedGrantsAllUsagePermissions() {
        assertEquals(
                Set.of(CCConstants.PERMISSION_READ, CCConstants.PERMISSION_READ_PREVIEW, CCConstants.PERMISSION_READ_ALL, CCConstants.PERMISSION_DOWNLOAD_CONTENT),
                new HashSet<>(NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED))
        );
    }

    @Test
    void restrictedWithoutUserGrantsReadOnly() {
        restrict(NODE, Set.of());
        requestingAppUser(null);
        assertEquals(List.of(CCConstants.PERMISSION_READ), NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED));
    }

    @Test
    void restrictedGrantsRestrictedAccessPermissions() {
        // ReadAll in ccm:restricted_access_permissions also includes ReadPreview (resolved by NodeServiceHelper)
        restrict(NODE, Set.of(CCConstants.PERMISSION_READ_ALL, CCConstants.PERMISSION_READ_PREVIEW));
        requestingAppUser(null);
        assertEquals(
                Set.of(CCConstants.PERMISSION_READ, CCConstants.PERMISSION_READ_PREVIEW, CCConstants.PERMISSION_READ_ALL),
                new HashSet<>(NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED))
        );
    }

    @Test
    void restrictedGrantsPermissionsOfRequestingAppUser() {
        restrict(NODE, Set.of());
        requestingAppUser(USER);
        userHasPermission(USER, NODE, CCConstants.PERMISSION_DOWNLOAD_CONTENT);
        assertEquals(
                Set.of(CCConstants.PERMISSION_READ, CCConstants.PERMISSION_DOWNLOAD_CONTENT),
                new HashSet<>(NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED))
        );
    }

    @Test
    void restrictedIgnoresProxyUser() {
        restrict(NODE, Set.of());
        requestingAppUser(CCConstants.PROXY_USER);
        userHasPermission(CCConstants.PROXY_USER, NODE, CCConstants.PERMISSION_READ_ALL);
        assertEquals(List.of(CCConstants.PERMISSION_READ), NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED));
    }

    @Test
    void restrictedUsesAuthenticatedUserWithoutApp() {
        // e.g. lti or unsigned X-Edu-User-Id: no user in the session, the user is logged in
        restrict(NODE, Set.of());
        authenticationUtilMockedStatic.when(AuthenticationUtil::getFullyAuthenticatedUser).thenReturn(USER);
        userHasPermission(USER, NODE, CCConstants.PERMISSION_READ_ALL);
        assertEquals(
                Set.of(CCConstants.PERMISSION_READ, CCConstants.PERMISSION_READ_ALL),
                new HashSet<>(NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED))
        );
    }

    @Test
    void childObjectOfRestrictedParentIsRestricted() {
        restrict(PARENT, Set.of());
        requestingAppUser(null);
        assertEquals(List.of(CCConstants.PERMISSION_READ), NodeServiceInterceptor.getUsagePermissions(NODE, PARENT, REQUESTED));
    }

    @Test
    void readOnlyRequestSkipsRestrictedAccessLookup() {
        restrict(NODE, Set.of());
        assertEquals(
                List.of(CCConstants.PERMISSION_READ),
                NodeServiceInterceptor.getUsagePermissions(NODE, NODE, List.of(CCConstants.PERMISSION_READ))
        );
        nodeServiceHelperMockedStatic.verify(() -> NodeServiceHelper.getRestrictedAccessGrantedPermissions(ArgumentMatchers.any()), Mockito.never());
    }
}
