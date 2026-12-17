package org.edu_sharing.service.bulk;


import org.alfresco.service.cmr.repository.NodeRef;
import org.edu_sharing.restservices.DAOException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public interface BulkService {

    NodeRef getPrimaryFolder();

    NodeRef getGroupFolder(String name);

    NodeRef sync(String group, List<String> match, List<String> groupBy, String type, List<String> aspects, Map<String, String[]> properties, boolean forceUpdate);

    List<NodeRef> list(Map<String, String[]> properties) throws Exception;

    /**
     * same as list, but uses the (fast, but only eventually consistent) elastic search index instead of the synchronized lookup
     * the returned refs already contain the indexed properties/aspects
     *
     * @param propertyFilter the (short) properties to load from the index, null or "-all-" for all properties
     */
    List<org.edu_sharing.service.model.NodeRef> listFromIndex(Map<String, String[]> properties, List<String> propertyFilter) throws Exception;

    NodeRef find(Map<String, String[]> properties) throws Exception;

    List<BulkRun> runs(String replicationsource, BulkRun.RunState filterByState) throws DAOException;
}
