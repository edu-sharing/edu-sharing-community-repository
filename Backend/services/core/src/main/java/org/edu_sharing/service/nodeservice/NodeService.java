package org.edu_sharing.service.nodeservice;

import lombok.NonNull;
import org.alfresco.service.cmr.repository.*;
import org.alfresco.service.namespace.QName;
import org.apache.commons.lang3.NotImplementedException;
import org.apache.log4j.Logger;
import org.edu_sharing.repository.client.rpc.User;
import org.edu_sharing.restservices.node.v1.model.RevokeDetails;
import org.edu_sharing.service.handleservice.HandleService;
import org.edu_sharing.service.nodeservice.model.GetPreviewResult;
import org.edu_sharing.service.permission.HandleMode;
import org.edu_sharing.service.permission.HandleParam;
import org.edu_sharing.service.search.model.SortDefinition;

import java.io.InputStream;
import java.io.Serializable;
import java.util.*;


public interface NodeService {


	void updateNode(String nodeId, Map<String, String[]> props, boolean obeyMds) throws Throwable;

    void createAssoc(String parentId, String childId, String assocName);

    NodeRef copyNode(String nodeId, String toNodeId, String assocType, boolean copyChildren, String nameOfCopy);

    String createNode(String parentId, String nodeType, Map<String, String[]> props) throws Throwable;

    default String createNode(String parentId, String nodeType, HashMap<String, String[]> props, String childAssociation) throws Throwable {
        return createNode(parentId, nodeType, props, childAssociation, true, null);
    }

    String createNode(String parentId, String nodeType, Map<String, String[]> props, String childAssociation, boolean obeyMds, String[] aspects) throws Throwable;

    String createNodeBasic(String parentID, String nodeTypeString, Map<String, ?> _props);

    String createNodeBasic(StoreRef store, String parentID, String nodeTypeString, String childAssociation,
                           Map<String, ?> _props);

    String findNodeByName(String parentId, String name);

    NodeRef copyNode(String sourceId, String nodeId, boolean withChildren) throws Throwable;

    String getCompanyHome();

    Map<String, String[]> getNameProperty(String name);

    Map<String, Map<String, Object>> getChildrenPropsByType(StoreRef store, String nodeId, String type);

    List<NodeRef> getChildrenRecursive(StoreRef store, String nodeId, List<String> types, RecurseMode recurseMode);

    NodeRef getChild(StoreRef store, String parentId, String type, String property, Serializable value);

    String getType(String storeProtocol, String storeId, String nodeId);

    default String getType(String nodeId) {
        return getType(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), nodeId);
    }

    void setOwner(String nodeId, String username);

    void setPermissions(String nodeId, String authority, String[] permissions, Boolean inheritPermission) throws Exception;

    String getUserInbox(boolean createIfNotExists);

    String getUserSavedSearch(boolean createIfNotExists);

    String getPrimaryParent(String nodeId);

    default List<ChildAssociationRef> getChildrenChildAssociationRef(String parentID) {
        return getChildrenChildAssociationRefAssoc(parentID, null, null, new SortDefinition());
    }

    <T> List<T> sortNodeRefList(List<T> list, List<String> filter, SortDefinition sortDefinition);

    List<ChildAssociationRef> getChildrenChildAssociationRefType(String parentID, String childType);

    List<ChildAssociationRef> getChildrenChildAssociationRefAssoc(String parentID, String asoocName, List<String> filter, SortDefinition sortDefinition);

    String createVersion(String nodeId) throws Exception;

    void deleteVersionHistory(String nodeId) throws Exception;

    /**
     * same as the {@link InputStream} based overload, but avoids spooling the content to a
     * temporary file a second time for mimetype detection when the caller already has it on disk
     * (e.g. an assembled chunked upload).
     */
    void writeContent(final StoreRef store, final String nodeID, final java.io.File content, final String mimetype, String _encoding,
                      final String property) throws Exception;

    void writeContent(final StoreRef store, final String nodeID, final InputStream content, final String mimetype, String _encoding,
                      final String property) throws Exception;

    /**
     * Same as the {@link InputStream} based overload, but the content is only written if the current content hash of
     * the written node matches the given condition. The check runs in the same transaction that binds the content.
     *
     * @param ifMatch the condition, null or unconditional = no check
     * @throws ContentHashMismatchException if the condition does not hold
     */
    default void writeContent(final StoreRef store, final String nodeID, final InputStream content, final String mimetype, String _encoding,
                              final String property, final IfMatch ifMatch) throws Exception {
        if (ifMatch != null && ifMatch.isConditional()) {
            throw new UnsupportedOperationException("Conditional content write is not supported by " + getClass().getSimpleName());
        }
        writeContent(store, nodeID, content, mimetype, _encoding, property);
    }

    void removeNode(String nodeID, String fromID);

    Map<String, Object> getProperties(String storeProtocol, String storeId, String nodeId) throws Throwable;

    /**
     * this method is called when a local object has ccm:remoterepositry aspect, and all local properties will get
     * updated on the fly with the properties provided by this method
     */
    Map<String, Object> getPropertiesDynamic(String storeProtocol, String storeId, String nodeId) throws Throwable;

    /**
     * this method is called when a local object has ccm:remoterepositry aspect and the node should be stored localy
     * You can define which properties should be copied locally and which should be fetched dynamically by skipping them here
     */
    Map<String, Object> getPropertiesPersisting(String storeProtocol, String storeId, String nodeId) throws Throwable;

    default boolean hasAspect(String storeProtocol, String storeId, String nodeId, String aspect) {
        return Arrays.asList(getAspects(storeProtocol, storeId, nodeId)).contains(aspect);
    }

    String[] getAspects(String storeProtocol, String storeId, String nodeId);

    ContentReader getContentReader(String storeProtocol, String storeId, String nodeId, String version, String contentProp);

	Serializable getVersionProperty(String protocol, String storeId, String nodeId, String property, String version);

	InputStream getContent(String storeProtocol, String storeId, String nodeId, String version, String contentProp) throws Throwable;

    Long getContentLength(String storeProtocol, String storeId, String nodeId, String version, String contentProp) throws Throwable;

    String getContentHash(String storeProtocol, String storeId, String nodeId, String version, String contentProp);

    void addAspect(String nodeId, String aspect);

    void moveNode(String newParentId, String childAssocType, String nodeId);

    void revertVersion(String nodeId, String verLbl) throws Exception;

    default void revertVersionNoRollback(String nodeId, String verLbl) throws Exception {
        revertVersionNoRollback(nodeId, verLbl, Collections.emptyList());
    }

    /**
     * @param propertiesToKeep properties which are not restored from the given version, i.e. the
     *                         current value of the live node survives the revert.
     *                         Useful e.g. for cm:name, which can not be reverted if a sibling
     *                         meanwhile owns that name ("Duplicate child name not allowed")
     */
    default void revertVersionNoRollback(String nodeId, String verLbl, Collection<QName> propertiesToKeep) throws Exception {
        throw new NotImplementedException();
    }

    Map<String, Map<String, Object>> getVersionHistory(String nodeId) throws Throwable;

    @NonNull
    List<String> getVersionLabelsHistory(String nodeId);

    /**
     * Import the node from a foreign repository to the local one, and return the local node Ref
     *
     * @param nodeId
     * @param localParent
     * @return
     * @throws Exception
     * @throws Throwable
     */
    String importNode(String nodeId, String localParent) throws Throwable;

    User getOwner(String storeId, String storeProtocol, String nodeId);

    void removeNode(String nodeId, String parentId, boolean recycle);

    void removeNode(String potocol, String store, String nodeId);

    void removeNodeForce(String storeProtocol, String storeId, String nodeId, boolean recycle);

    void removeAspect(String nodeId, String aspect);

    void updateNodeNative(String nodeId, Map<String, ?> _props);

    void removeProperty(String storeProtocol, String storeId, String nodeId, String property);

    boolean exists(String protocol, String store, String nodeId);

    default boolean exists(StoreRef storeRef, String id) {
        return exists(storeRef.getProtocol(), storeRef.getIdentifier(), id);
    }

    default boolean exists(String id) {
        return exists(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, id);
    }

    default String getProperty(String storeProtocol, String storeId, String nodeId, String property) {
        try {
            return (String) getProperties(storeProtocol, storeId, nodeId).get(property);
        } catch (Throwable t) {
            Logger.getLogger(NodeService.class).warn(t);
            return null;
        }
    }


    String getPreviewUrl(String storeProtocol, String storeId, String nodeId, String version);

    String getTemplateNode(String nodeId, boolean createIfNotExists) throws Throwable;

    /**
     * Sets the properties for this node's template (inherit metadata to child nodes)
     * Should only be supported for folder types
     *
     * @param nodeId
     * @param properties
     */
    void setTemplateProperties(String nodeId, Map<String, String[]> properties) throws Throwable;

    /**
     * Set if the inherition of properties is enabled for this folder
     *
     * @param nodeId
     * @param enable
     */
    void setTemplateStatus(String nodeId, Boolean enable) throws Throwable;

    String getPrimaryParent(String protocol, String store, String nodeId);

    String getContentMimetype(String protocol, String storeId, String nodeId);

    List<AssociationRef> getNodesByAssoc(String nodeId, AssocInfo assoc);

    void setProperty(String protocol, String storeId, String nodeId, String property, Serializable value, boolean skipDefinitionChecks);

    default void setProperty(StoreRef storeRef, String nodeId, String property, Serializable value, boolean skipDefinitionChecks) {
        setProperty(storeRef.getProtocol(), storeRef.getIdentifier(), nodeId, property, value, skipDefinitionChecks);
    }

    default void setProperty(String nodeId, String property, Serializable value, boolean skipDefinitionChecks) {
        setProperty(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId, property, value, skipDefinitionChecks);
    }

    GetPreviewResult getPreview(String storeProtocol, String storeIdentifier, String nodeId, Map<String, Object> nodeProps, String version);

    Collection<org.edu_sharing.service.model.NodeRef> getFrontpageNodes() throws Throwable;

    Serializable getPropertyNative(String storeProtocol, String storeId, String nodeId, String property) throws Throwable;

    void keepModifiedDate(String storeProtocol, String storeId, String nodeId, Runnable task);

    void syncPublished(String nodeId, HandleParam handleParam) throws Throwable;

    NodeRef getPublishedCopy(String nodeId);

    /**
     * create a published copy of the node
     * if handle mode is set, a handle and or doi should also be generated
     */
    String publishCopy(String nodeId, HandleParam handleParam) throws Throwable;

    default void createHandle(NodeRef nodeRef, List<String> publishedCopies, HandleService service, HandleMode handleMode) throws Exception {
        throw new NotImplementedException();
    }

    /**
     * Get all published copies of this node
     *
     * @return
     */
    List<String> getPublishedCopies(String nodeId);


    /**
	 * Returns the original NodeRef of the given node id.
	 * Resolves both collection references (ccm:collection_io_reference) and published copies
	 * (ccm:io_published_original). Use {@link #getReferenceOriginalNode(String)} to resolve
	 * collection references only.
     * @param nodeId
     * @return
     */
    NodeRef getOriginalNode(String nodeId);

	/**
	 * Returns the original NodeRef of the given node id, resolving collection references
	 * (ccm:collection_io_reference to ccm:original) only.
	 * Published copies (ccm:io_published_original) are NOT followed, so the copy keeps its
	 * own identity. Use this when a published copy must remain distinct from its origin,
	 * for example for content-bound data such as fulltext.
	 * @param nodeId
	 * @return
	 */
    NodeRef getReferenceOriginalNode(String nodeId);

    /**
     * revoke a published copy
     *
     * @param id
     * @param details
     */
    void revokeNode(String storeProtocol, String storeId, String id, RevokeDetails details) throws Throwable;


    void touch(String nodeId, boolean silentUpdate);
}
