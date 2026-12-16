package org.edu_sharing.restservices;

import org.alfresco.repo.content.MimetypeMap;
import org.alfresco.repo.policy.BehaviourFilter;
import org.alfresco.repo.security.permissions.AccessDeniedException;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.service.ServiceRegistry;
import org.alfresco.service.cmr.repository.ContentReader;
import org.alfresco.service.cmr.repository.ContentService;
import org.alfresco.service.cmr.repository.ContentWriter;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.NodeService;
import org.alfresco.service.cmr.repository.StoreRef;
import org.alfresco.service.namespace.QName;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.tools.cache.RepositoryCache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;

class NodeDaoContentPropertyTest {

    private static final String NODE_ID = "node-id";
    private static final NodeRef NODE_REF = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, NODE_ID);
    private static final QName COMPENDIUM = QName.createQName(CCConstants.CCM_PROP_AI_COMPENDIUM);

    private ContentService contentService;
    private NodeService nodeService;
    private RepositoryCache repositoryCache;
    private BehaviourFilter behaviourFilter;
    private RepositoryDao homeRepository;

    private MockedStatic<AlfAppContextGate> alfAppContextGate;

    @BeforeEach
    void beforeEach() throws Throwable {
        contentService = mock(ContentService.class);
        nodeService = mock(NodeService.class);
        repositoryCache = mock(RepositoryCache.class);
        behaviourFilter = mock(BehaviourFilter.class);
        homeRepository = mock(RepositoryDao.class);
        when(homeRepository.isHomeRepo()).thenReturn(true);

        RetryingTransactionHelper transactionHelper = mock(RetryingTransactionHelper.class);
        when(transactionHelper.doInTransaction(any())).thenAnswer(invocation ->
                invocation.<RetryingTransactionHelper.RetryingTransactionCallback<Object>>getArgument(0).execute());

        ServiceRegistry serviceRegistry = mock(ServiceRegistry.class);
        when(serviceRegistry.getContentService()).thenReturn(contentService);
        when(serviceRegistry.getNodeService()).thenReturn(nodeService);
        when(serviceRegistry.getRetryingTransactionHelper()).thenReturn(transactionHelper);

        ApplicationContext applicationContext = mock(ApplicationContext.class);
        when(applicationContext.getBean(ServiceRegistry.SERVICE_REGISTRY)).thenReturn(serviceRegistry);
        when(applicationContext.getBean(RepositoryCache.class)).thenReturn(repositoryCache);
        when(applicationContext.getBean("policyBehaviourFilter", BehaviourFilter.class)).thenReturn(behaviourFilter);
        alfAppContextGate = Mockito.mockStatic(AlfAppContextGate.class);
        alfAppContextGate.when(AlfAppContextGate::getApplicationContext).thenReturn(applicationContext);
    }

    @AfterEach
    void afterEach() {
        alfAppContextGate.close();
    }

    @Test
    void getReturnsTheStoredText() throws DAOException {
        ContentReader reader = mock(ContentReader.class);
        when(reader.exists()).thenReturn(true);
        when(reader.getContentString()).thenReturn("# Kompendium äöü");
        when(contentService.getReader(NODE_REF, COMPENDIUM)).thenReturn(reader);

        assertEquals("# Kompendium äöü", NodeDao.getContentProperty(homeRepository, NODE_ID, "ccm:ai_compendium"));
        assertEquals("# Kompendium äöü", NodeDao.getContentProperty(homeRepository, NODE_ID, CCConstants.CCM_PROP_AI_COMPENDIUM));
    }

    @Test
    void getReturnsNullWithoutText() throws DAOException {
        when(contentService.getReader(NODE_REF, COMPENDIUM)).thenReturn(null);

        assertNull(NodeDao.getContentProperty(homeRepository, NODE_ID, "ccm:ai_compendium"));
    }

    @Test
    void getFailsWithoutReadPermission() {
        when(contentService.getReader(NODE_REF, COMPENDIUM)).thenThrow(new AccessDeniedException("denied"));

        assertThrows(DAOSecurityException.class, () -> NodeDao.getContentProperty(homeRepository, NODE_ID, "ccm:ai_compendium"));
    }

    @Test
    void setWritesTheTextAsUtf8WithoutPoliciesAndClearsTheCache() throws DAOException {
        ContentWriter writer = mock(ContentWriter.class);
        when(contentService.getWriter(NODE_REF, COMPENDIUM, true)).thenReturn(writer);

        NodeDao.setContentProperty(homeRepository, NODE_ID, "ccm:ai_compendium", "# Kompendium");

        verify(writer).setMimetype(MimetypeMap.MIMETYPE_TEXT_PLAIN);
        verify(writer).setEncoding(StandardCharsets.UTF_8.name());
        InOrder order = inOrder(behaviourFilter, writer);
        order.verify(behaviourFilter).disableBehaviour(NODE_REF);
        order.verify(writer).putContent("# Kompendium");
        order.verify(behaviourFilter).enableBehaviour(NODE_REF);
        verify(nodeService, never()).removeProperty(any(), any());
        verify(repositoryCache).remove(NODE_ID);
    }

    @Test
    void setRemovesThePropertyWhenBlank() throws DAOException {
        NodeDao.setContentProperty(homeRepository, NODE_ID, "ccm:ai_compendium", "  ");
        NodeDao.setContentProperty(homeRepository, NODE_ID, "ccm:ai_compendium", null);

        verify(nodeService, times(2)).removeProperty(NODE_REF, COMPENDIUM);
        verify(contentService, never()).getWriter(any(), any(), anyBoolean());
        verify(repositoryCache, times(2)).remove(NODE_ID);
    }

    @Test
    void setFailsWithoutWritePermission() {
        when(contentService.getWriter(NODE_REF, COMPENDIUM, true)).thenThrow(new AccessDeniedException("denied"));

        assertThrows(DAOSecurityException.class, () -> NodeDao.setContentProperty(homeRepository, NODE_ID, "ccm:ai_compendium", "# Kompendium"));
        verify(behaviourFilter).enableBehaviour(NODE_REF);
        verify(repositoryCache, never()).remove(any());
    }

    @Test
    void rejectsContentPropertiesOutsideTheWhitelist() {
        assertThrows(DAOValidationException.class, () -> NodeDao.getContentProperty(homeRepository, NODE_ID, "ccm:fulltext_content"));
        assertThrows(DAOValidationException.class, () -> NodeDao.setContentProperty(homeRepository, NODE_ID, "ccm:fulltext_content", "x"));
        verifyNoInteractions(contentService, nodeService);
    }

    @Test
    void rejectsOtherProperties() {
        assertThrows(DAOValidationException.class, () -> NodeDao.setContentProperty(homeRepository, NODE_ID, "ccm:collection_speaking", "true"));
        verifyNoInteractions(contentService, nodeService);
    }

    @Test
    void rejectsUnknownPropertiesAndMissingNames() {
        assertThrows(DAOValidationException.class, () -> NodeDao.getContentProperty(homeRepository, NODE_ID, "ccm:unknown"));
        assertThrows(DAOValidationException.class, () -> NodeDao.getContentProperty(homeRepository, NODE_ID, null));
        assertThrows(DAOValidationException.class, () -> NodeDao.getContentProperty(homeRepository, NODE_ID, "no-namespace"));
    }

    @Test
    void rejectsNodesOfOtherRepositories() {
        RepositoryDao remote = mock(RepositoryDao.class);
        when(remote.isHomeRepo()).thenReturn(false);

        assertThrows(DAOValidationException.class, () -> NodeDao.getContentProperty(remote, NODE_ID, "ccm:ai_compendium"));
        verifyNoInteractions(contentService);
    }
}
