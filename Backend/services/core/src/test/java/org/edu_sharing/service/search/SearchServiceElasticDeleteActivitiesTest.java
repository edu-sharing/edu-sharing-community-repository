package org.edu_sharing.service.search;

import co.elastic.clients.elasticsearch.core.DeleteByQueryRequest;
import org.alfresco.repo.model.Repository;
import org.alfresco.repo.security.permissions.impl.model.PermissionModel;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.service.cmr.repository.NodeService;
import org.alfresco.service.cmr.security.AuthenticationService;
import org.alfresco.service.cmr.security.AuthorityService;
import org.edu_sharing.alfresco.service.guest.GuestService;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.MCAlfrescoAPIClient;
import org.edu_sharing.repository.server.tools.cache.UserCache;
import org.edu_sharing.service.permission.PermissionService;
import org.edu_sharing.service.toolpermission.ToolPermissionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Covers {@link SearchServiceElastic#deleteUserActivitiesByUsername}: the delete-by-query request
 * requires an index, otherwise building it throws a MissingRequiredPropertyException.
 */
class SearchServiceElasticDeleteActivitiesTest {

    private MockedConstruction<MCAlfrescoAPIClient> mcAlfrescoApiClientMocked;
    private SearchServiceElastic underTest;

    @BeforeEach
    void beforeEach() {
        mcAlfrescoApiClientMocked = Mockito.mockConstruction(MCAlfrescoAPIClient.class);
        underTest = Mockito.spy(new SearchServiceElastic(
                Mockito.mock(PermissionModel.class),
                Mockito.mock(GuestService.class),
                Mockito.mock(PermissionService.class),
                Mockito.mock(org.edu_sharing.service.authority.AuthorityService.class),
                Mockito.mock(org.alfresco.service.cmr.search.SearchService.class),
                Mockito.mock(RetryingTransactionHelper.class),
                Mockito.mock(AuthorityService.class),
                Mockito.mock(AuthenticationService.class),
                Mockito.mock(ToolPermissionService.class),
                Mockito.mock(NodeService.class),
                Mockito.mock(AuthenticationToolAPI.class),
                Mockito.mock(Repository.class),
                Mockito.mock(UserCache.class)));
    }

    @AfterEach
    void afterEach() {
        mcAlfrescoApiClientMocked.close();
    }

    @Test
    void deleteUserActivitiesByUsername_targetsWorkspaceIndex() throws IOException {
        // Arrange
        Mockito.doReturn(null).when(underTest).deleteByQuery(Mockito.any(DeleteByQueryRequest.class));

        // Act
        underTest.deleteUserActivitiesByUsername("tester");

        // Assert
        ArgumentCaptor<DeleteByQueryRequest> captor = ArgumentCaptor.forClass(DeleteByQueryRequest.class);
        Mockito.verify(underTest).deleteByQuery(captor.capture());
        assertEquals(List.of(SearchServiceElastic.WORKSPACE_INDEX), captor.getValue().index());
    }
}
