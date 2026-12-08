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
import org.edu_sharing.service.toolpermission.ToolPermissionService;
import org.edu_sharing.service.toolpermission.ToolPermissionServiceFactory;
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
 * and the permissions of the requesting user are granted.
 * On remote objects, the content is only granted if the requesting user has the toolpermission of the remote repository
 */
class NodeServiceInterceptorUsagePermissionsTest {
    private static final String NODE = "node";
    private static final String PARENT = "parent";
    private static final String USER = "student";
    private static final String REMOTE_REPOSITORY = "pixabay";
    private static final String REMOTE_TOOLPERMISSION = CCConstants.CCM_VALUE_TOOLPERMISSION_REPOSITORY_PREFIX + REMOTE_REPOSITORY;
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
    private MockedStatic<ToolPermissionServiceFactory> toolPermissionServiceFactoryMockedStatic;
    private ToolPermissionService toolPermissionService;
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

        // no toolpermission for anyone, see userHasToolPermission
        toolPermissionService = Mockito.mock(ToolPermissionService.class);
        toolPermissionServiceFactoryMockedStatic = Mockito.mockStatic(ToolPermissionServiceFactory.class);
        toolPermissionServiceFactoryMockedStatic.when(ToolPermissionServiceFactory::getInstance).thenReturn(toolPermissionService);
    }

    @AfterEach
    void tearDown() {
        toolPermissionServiceFactoryMockedStatic.close();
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
     * the node is a placeholder for an object of the remote repository REMOTE_REPOSITORY
     */
    private void remote(String nodeId) {
        nodeServiceHelperMockedStatic.when(() -> NodeServiceHelper.getRemoteRepositoryId(ref(nodeId)))
                .thenReturn(REMOTE_REPOSITORY);
    }

    private void userHasToolPermission(String user, String toolPermission) {
        when(toolPermissionService.hasToolPermissionForUser(user, toolPermission)).thenReturn(true);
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

    @Test
    void remoteWithToolPermissionGrantsAllUsagePermissions() {
        remote(NODE);
        requestingAppUser(USER);
        userHasToolPermission(USER, REMOTE_TOOLPERMISSION);
        assertEquals(
                Set.of(CCConstants.PERMISSION_READ, CCConstants.PERMISSION_READ_PREVIEW, CCConstants.PERMISSION_READ_ALL, CCConstants.PERMISSION_DOWNLOAD_CONTENT),
                new HashSet<>(NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED))
        );
    }

    @Test
    void remoteWithoutToolPermissionGrantsReadOnly() {
        remote(NODE);
        requestingAppUser(USER);
        assertEquals(List.of(CCConstants.PERMISSION_READ), NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED));
    }

    @Test
    void remoteChecksToolPermissionOfRequestingAppUserNotProxyUser() {
        remote(NODE);
        requestingAppUser(USER);
        userHasToolPermission(CCConstants.PROXY_USER, REMOTE_TOOLPERMISSION);
        assertEquals(List.of(CCConstants.PERMISSION_READ), NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED));
    }

    @Test
    void remoteWithoutUserGrantsAllUsagePermissions() {
        // older lms plugins send no (signed) user: the toolpermission was checked when the usage was created
        remote(NODE);
        requestingAppUser(null);
        assertEquals(
                Set.of(CCConstants.PERMISSION_READ, CCConstants.PERMISSION_READ_PREVIEW, CCConstants.PERMISSION_READ_ALL, CCConstants.PERMISSION_DOWNLOAD_CONTENT),
                new HashSet<>(NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED))
        );
        Mockito.verifyNoInteractions(toolPermissionService);
    }

    @Test
    void childObjectOfRemoteParentRequiresToolPermission() {
        remote(PARENT);
        requestingAppUser(USER);
        assertEquals(List.of(CCConstants.PERMISSION_READ), NodeServiceInterceptor.getUsagePermissions(NODE, PARENT, REQUESTED));
    }

    @Test
    void remoteWithToolPermissionStillAppliesRestrictedAccess() {
        remote(NODE);
        restrict(NODE, Set.of());
        requestingAppUser(USER);
        userHasToolPermission(USER, REMOTE_TOOLPERMISSION);
        assertEquals(List.of(CCConstants.PERMISSION_READ), NodeServiceInterceptor.getUsagePermissions(NODE, NODE, REQUESTED));
    }

    @Test
    void readOnlyRequestSkipsRemoteRepositoryLookup() {
        remote(NODE);
        NodeServiceInterceptor.getUsagePermissions(NODE, NODE, List.of(CCConstants.PERMISSION_READ));
        nodeServiceHelperMockedStatic.verify(() -> NodeServiceHelper.getRemoteRepositoryId(ArgumentMatchers.any()), Mockito.never());
    }

    @Test
    void remoteUsageAccessWithoutToolPermissionIsRestricted() {
        remote(NODE);
        requestingAppUser(USER);
        when(context.isSingleUseNodeId(NODE)).thenReturn(true);
        assertEquals(true, NodeServiceInterceptor.isRemoteRepositoryRestricted(NODE));
    }

    @Test
    void remoteUsageAccessWithToolPermissionIsNotRestricted() {
        remote(NODE);
        requestingAppUser(USER);
        userHasToolPermission(USER, REMOTE_TOOLPERMISSION);
        when(context.isSingleUseNodeId(NODE)).thenReturn(true);
        assertEquals(false, NodeServiceInterceptor.isRemoteRepositoryRestricted(NODE));
    }

    @Test
    void remoteAccessWithoutUsageIsNotRestrictedHere() {
        // without a usage, the toolpermission is enforced when reading the metadata (checkReadMetadataPermissions)
        remote(NODE);
        requestingAppUser(USER);
        when(context.isSingleUseNodeId(NODE)).thenReturn(false);
        assertEquals(false, NodeServiceInterceptor.isRemoteRepositoryRestricted(NODE));
        nodeServiceHelperMockedStatic.verify(() -> NodeServiceHelper.getRemoteRepositoryId(ArgumentMatchers.any()), Mockito.never());
    }

    /**
     * the node is a collection reference to an object of the remote repository REMOTE_REPOSITORY
     */
    private void remoteCollectionReference(String nodeId) {
        nodeServiceHelperMockedStatic.when(() -> NodeServiceHelper.getCollectionReferenceRemoteRepositoryId(ref(nodeId)))
                .thenReturn(REMOTE_REPOSITORY);
    }

    @Test
    void remoteCollectionReferenceWithoutToolPermissionIsRestricted() {
        // same as restricted access (licensed media): the reference stays visible, its content is restricted
        remoteCollectionReference(NODE);
        assertEquals(true, NodeServiceInterceptor.isRemoteRepositoryRestricted(NODE));
    }

    @Test
    void remoteCollectionReferenceChecksToolPermissionOfCurrentUser() {
        remoteCollectionReference(NODE);
        when(toolPermissionService.hasToolPermission(REMOTE_TOOLPERMISSION)).thenReturn(true);
        assertEquals(false, NodeServiceInterceptor.isRemoteRepositoryRestricted(NODE));
    }

    @Test
    void localCollectionReferenceIsNotRestricted() {
        assertEquals(false, NodeServiceInterceptor.isRemoteRepositoryRestricted(NODE));
        Mockito.verifyNoInteractions(toolPermissionService);
    }

    @Test
    void remoteCollectionReferenceViaUsageChecksRequestingAppUser() {
        remote(NODE);
        remoteCollectionReference(NODE);
        requestingAppUser(USER);
        userHasToolPermission(USER, REMOTE_TOOLPERMISSION);
        when(context.isSingleUseNodeId(NODE)).thenReturn(true);
        assertEquals(false, NodeServiceInterceptor.isRemoteRepositoryRestricted(NODE));
        Mockito.verify(toolPermissionService, Mockito.never()).hasToolPermission(ArgumentMatchers.anyString());
    }
}
