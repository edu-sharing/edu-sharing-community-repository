package org.edu_sharing.alfresco.policy;

import org.alfresco.repo.node.NodeServicePolicies;
import org.alfresco.repo.node.NodeServicePolicies.OnMoveNodePolicy;
import org.alfresco.repo.policy.JavaBehaviour;
import org.alfresco.repo.policy.PolicyComponent;
import org.alfresco.service.cmr.repository.ChildAssociationRef;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.NodeService;
import org.alfresco.service.namespace.QName;
import org.edu_sharing.repository.client.tools.CCConstants;

import java.io.Serializable;
import java.util.Objects;

/**
 * collection moved into another collection:
 * <ul>
 *     <li>sets collection level0 to false when a root collection is moved to a subcollection</li>
 *     <li>the moved collection and all its sub collections take the scope of the new parent
 *     ({@code ccm:collection_scope_group}, none if the parent belongs to no scope), like a collection created there.
 *     Moving to a place outside of collections (e.g. back to the root) keeps the scope.</li>
 * </ul>
 */
public class OnMoveCollectionPolicy implements OnMoveNodePolicy {

    NodeService nodeService;

    PolicyComponent policyComponent;

    QName aspectCollection = QName.createQName(CCConstants.CCM_ASPECT_COLLECTION);
    QName propertyLevel0 = QName.createQName(CCConstants.CCM_PROP_MAP_COLLECTIONLEVEL0);
    QName propertyScopeGroup = QName.createQName(CCConstants.CCM_PROP_COLLECTION_SCOPE_GROUP);

    public void init() {
        policyComponent.bindClassBehaviour(NodeServicePolicies.OnMoveNodePolicy.QNAME, QName.createQName(CCConstants.CCM_TYPE_MAP), new JavaBehaviour(this, "onMoveNode"));
    }

    @Override
    public void onMoveNode(ChildAssociationRef oldChildAssocRef, ChildAssociationRef newChildAssocRef) {
        NodeRef toMove = newChildAssocRef.getChildRef();
        NodeRef newParent = newChildAssocRef.getParentRef();
        if (!nodeService.hasAspect(toMove, aspectCollection) || !nodeService.hasAspect(newParent, aspectCollection)) {
            return;
        }
        if (Boolean.TRUE.equals(nodeService.getProperty(toMove, propertyLevel0))) {
            nodeService.setProperty(toMove, propertyLevel0, false);
        }
        setScopeGroup(toMove, nodeService.getProperty(newParent, propertyScopeGroup));
    }

    /**
     * sets the scope group on the collection and all its sub collections (references are content, they have no scope group)
     */
    void setScopeGroup(NodeRef collection, Serializable scopeGroup) {
        if (!Objects.equals(nodeService.getProperty(collection, propertyScopeGroup), scopeGroup)) {
            if (scopeGroup == null) {
                nodeService.removeProperty(collection, propertyScopeGroup);
            } else {
                nodeService.setProperty(collection, propertyScopeGroup, scopeGroup);
            }
        }
        for (ChildAssociationRef child : nodeService.getChildAssocs(collection)) {
            if (child.isPrimary() && nodeService.hasAspect(child.getChildRef(), aspectCollection)) {
                setScopeGroup(child.getChildRef(), scopeGroup);
            }
        }
    }

    public void setNodeService(NodeService nodeService) {
        this.nodeService = nodeService;
    }

    public void setPolicyComponent(PolicyComponent policyComponent) {
        this.policyComponent = policyComponent;
    }
}
