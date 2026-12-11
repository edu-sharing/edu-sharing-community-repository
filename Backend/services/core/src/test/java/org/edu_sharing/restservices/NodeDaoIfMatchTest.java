package org.edu_sharing.restservices;

import org.alfresco.service.cmr.repository.StoreRef;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.service.nodeservice.IfMatch;
import org.edu_sharing.service.nodeservice.NodeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NodeDaoIfMatchTest {

    private static final String NODE_ID = "node-1";
    private static final String CONTENT_PROP = org.alfresco.model.ContentModel.PROP_CONTENT.toString();

    private NodeService nodeService;
    private NodeDao dao;

    @BeforeEach
    void setUp() throws Exception {
        nodeService = Mockito.mock(NodeService.class);
        // NodeDao is too heavy to construct, so the real methods run on a mock with the needed fields set
        dao = Mockito.mock(NodeDao.class, Mockito.CALLS_REAL_METHODS);
        set("nodeService", nodeService);
        set("nodeId", NODE_ID);
        set("storeProtocol", StoreRef.PROTOCOL_WORKSPACE);
        set("storeId", "SpacesStore");
        set("aspects", List.of());
        set("repoDao", Mockito.mock(RepositoryDao.class));
        when(nodeService.getContentHash(anyString(), anyString(), eq(NODE_ID), any(), eq(CONTENT_PROP))).thenReturn("-123");
    }

    private void set(String field, Object value) throws Exception {
        Field f = NodeDao.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(dao, value);
    }

    @Test
    void mismatch_throwsPreconditionFailedWithoutVersionOrWrite() throws Throwable {
        // Arrange
        InputStream is = new ByteArrayInputStream(new byte[]{1});

        // Act
        DAOPreconditionFailedException e = assertThrows(DAOPreconditionFailedException.class,
                () -> dao.changeContent(is, "text/plain", "comment", IfMatch.parse("\"999\"")));

        // Assert
        assertEquals("-123", e.getCurrentHash());
        verify(nodeService, never()).updateNode(anyString(), any(), anyBoolean());
        verify(nodeService, never()).writeContent(any(), any(), any(InputStream.class), any(), any(), any(), any(IfMatch.class));
    }

    @Test
    void matchingHash_marksVersionAndWritesWithExpectation() throws Throwable {
        // Arrange
        InputStream is = new ByteArrayInputStream(new byte[]{1});
        IfMatch ifMatch = IfMatch.parse("-123");

        // Act
        try {
            dao.changeContent(is, "text/plain", "comment", ifMatch);
        } catch (Throwable ignored) {
            // the result NodeDao can not be built without a repository, only the calls before are relevant
        }

        // Assert
        verify(nodeService).updateNode(eq(NODE_ID), any(), eq(true));
        verify(nodeService).writeContent(any(StoreRef.class), eq(NODE_ID), eq(is), eq("text/plain"), isNull(),
                eq(CCConstants.CM_PROP_CONTENT), eq(ifMatch));
    }

    @Test
    void noHeader_writesWithoutCheck() throws Throwable {
        // Arrange
        InputStream is = new ByteArrayInputStream(new byte[]{1});

        // Act
        try {
            dao.changeContent(is, "text/plain", null);
        } catch (Throwable ignored) {
            // the result NodeDao can not be built without a repository, only the calls before are relevant
        }

        // Assert
        verify(nodeService, never()).getContentHash(any(), any(), any(), any(), any());
        verify(nodeService).writeContent(any(StoreRef.class), eq(NODE_ID), eq(is), eq("text/plain"), isNull(),
                eq(CCConstants.CM_PROP_CONTENT), isNull(IfMatch.class));
    }
}
