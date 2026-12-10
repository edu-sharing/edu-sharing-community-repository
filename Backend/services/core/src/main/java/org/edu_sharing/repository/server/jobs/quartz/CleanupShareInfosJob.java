package org.edu_sharing.repository.server.jobs.quartz;

import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.service.ServiceRegistry;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.NodeService;
import org.alfresco.service.cmr.repository.StoreRef;
import org.alfresco.service.cmr.security.AccessPermission;
import org.alfresco.service.cmr.security.AccessStatus;
import org.alfresco.service.cmr.security.PermissionService;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.repository.server.jobs.quartz.annotation.JobDescription;
import org.edu_sharing.repository.server.jobs.quartz.annotation.JobFieldDescription;
import org.edu_sharing.service.share.ShareInfoData;
import org.edu_sharing.service.share.ShareInfoService;
import org.edu_sharing.service.share.ShareStatus;
import org.edu_sharing.service.share.ShareType;
import org.edu_sharing.service.share.ibatis.ShareInfoMapper;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Removes edu_share_info rows that no longer match the real Alfresco ACL of their node.
 * <p>
 * The share table is maintained live via AddedPermissionsEvent/RemovedPermissionEvent, but some paths change
 * the ACL without these events (e.g. permissions removed while an older version without share infos was
 * running, raw Alfresco permission changes, removals by a different user than the one who shared), so rows
 * can survive although the authority lost its access entry. Such rows show up in "shared with me".
 * <p>
 * A row is considered stale if
 * <ul>
 *     <li>it is a SHARED authority share and its sharedWith authority is not granted on the node anymore,
 *     neither directly nor inherited (inherited counts, since enabling inheritance creates shares as well)</li>
 *     <li>it is a link share whose ccm:share child node does not exist anymore (only with cleanupLinkShares)</li>
 *     <li>its node exists neither in the workspace nor in the archive store (only with cleanupOrphans)</li>
 * </ul>
 * REJECTED rows are only removed together with an orphaned node. Nodes in the archive store are left alone,
 * their rows are removed when the node is purged (see ShareInfoServiceImpl.beforePurgeNode).
 * <p>
 * Deletions go through {@link ShareInfoService#removeShares(List)}, which writes the DELETE oplog entries the
 * tracker needs to update the index. Safe to run repeatedly; runs as dry run unless test=false.
 */
@JobDescription(description = "Removes share infos (\"shared with me/by me\") that no longer match the node's ACL. Runs as dry run by default (test=true), set test=false to delete. Safe to run repeatedly.")
public class CleanupShareInfosJob extends AbstractJobMapAnnotationParams {

    static final int DEFAULT_BATCH_SIZE = 1000;
    private static final int MAX_SAMPLES_PER_REASON = 20;

    enum StaleReason {
        NOT_IN_ACL,
        LINK_TARGET_MISSING,
        ORPHAN
    }

    enum NodeState {
        EXISTS,
        ARCHIVED,
        MISSING
    }

    @JobFieldDescription(description = "dry run: only count and log stale rows, delete nothing (default true)", sampleValue = "true")
    private Boolean test;

    @JobFieldDescription(description = "rows read and deleted per batch (default 1000)", sampleValue = "1000")
    private Integer batchSize;

    @JobFieldDescription(description = "also remove link shares whose ccm:share child node does not exist anymore (default false)", sampleValue = "false")
    private Boolean cleanupLinkShares;

    @JobFieldDescription(description = "remove rows whose node exists neither in the workspace nor in the archive store (default true)", sampleValue = "true")
    private Boolean cleanupOrphans;

    @Autowired
    private ShareInfoMapper shareInfoMapper;

    @Autowired
    private ShareInfoService shareInfoService;

    private final ServiceRegistry serviceRegistry = (ServiceRegistry) AlfAppContextGate.getApplicationContext().getBean(ServiceRegistry.SERVICE_REGISTRY);
    private final NodeService nodeService = serviceRegistry.getNodeService();
    private final PermissionService permissionService = serviceRegistry.getPermissionService();

    @Override
    protected void executeInternal(JobExecutionContext jobExecutionContext) throws JobExecutionException {
        boolean dryRun = test == null || test;
        int limit = (batchSize == null || batchSize < 1) ? DEFAULT_BATCH_SIZE : batchSize;
        boolean doLinkShares = cleanupLinkShares != null && cleanupLinkShares;
        boolean doOrphans = cleanupOrphans == null || cleanupOrphans;

        logger.info("Starting share info cleanup (test=" + dryRun + ", batchSize=" + limit
                + ", cleanupLinkShares=" + doLinkShares + ", cleanupOrphans=" + doOrphans + ")");

        Map<StaleReason, Integer> staleCounts = new EnumMap<>(StaleReason.class);
        Map<StaleReason, List<String>> samples = new EnumMap<>(StaleReason.class);
        long[] totals = new long[3]; // rows, nodes, deleted
        long startTime = System.currentTimeMillis();

        AuthenticationUtil.runAsSystem(() -> {
            long afterId = 0;
            while (!isInterrupted) {
                List<ShareInfoData> page = shareInfoMapper.getAllAfterId(afterId, limit);
                if (page.isEmpty()) {
                    break;
                }
                afterId = page.get(page.size() - 1).getId();
                totals[0] += page.size();

                Map<String, List<ShareInfoData>> byNode = page.stream()
                        .collect(Collectors.groupingBy(ShareInfoData::getNodeId, LinkedHashMap::new, Collectors.toList()));
                totals[1] += byNode.size();

                List<Long> toDelete = new ArrayList<>();
                for (Map.Entry<String, List<ShareInfoData>> entry : byNode.entrySet()) {
                    NodeRef nodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, entry.getKey());
                    NodeState state = getNodeState(nodeRef);
                    Set<String> aclAuthorities = state == NodeState.EXISTS ? getAllowedAuthorities(nodeRef) : Collections.emptySet();
                    Map<StaleReason, List<ShareInfoData>> stale = findStale(entry.getValue(), state, aclAuthorities,
                            this::linkTargetExists, doLinkShares, doOrphans);
                    stale.forEach((reason, rows) -> {
                        staleCounts.merge(reason, rows.size(), Integer::sum);
                        List<String> reasonSamples = samples.computeIfAbsent(reason, r -> new ArrayList<>());
                        for (ShareInfoData row : rows) {
                            toDelete.add(row.getId());
                            if (reasonSamples.size() < MAX_SAMPLES_PER_REASON) {
                                reasonSamples.add(row.getNodeId() + " -> " + row.getSharedWith() + " (by " + row.getSharedBy() + ", " + row.getTimestamp() + ")");
                            }
                        }
                    });
                }

                if (!toDelete.isEmpty() && !dryRun) {
                    shareInfoService.removeShares(toDelete);
                    totals[2] += toDelete.size();
                }
                logger.info("Share info cleanup progress: " + totals[0] + " row(s) / " + totals[1] + " node(s) checked, stale so far: " + staleCounts);
            }
            return null;
        });

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("test", dryRun);
        result.put("interrupted", isInterrupted);
        result.put("rowsChecked", totals[0]);
        result.put("nodesChecked", totals[1]);
        result.put("stale", staleCounts);
        result.put("deleted", totals[2]);
        result.put("samples", samples);
        result.put("durationSeconds", (System.currentTimeMillis() - startTime) / 1000);
        logger.info("Share info cleanup finished: " + result);
        storeJobResultData(result);
    }

    /**
     * Decides which of the given rows of one node are stale. Kept free of any service access so it can be tested
     * on its own.
     *
     * @param rows             all (or a page of) share rows of a single node
     * @param state            where the node currently exists
     * @param aclAuthorities   authorities granted on the node (directly or inherited), only used if the node exists
     * @param linkTargetExists whether the ccm:share child node with the given id exists
     */
    static Map<StaleReason, List<ShareInfoData>> findStale(List<ShareInfoData> rows, NodeState state, Set<String> aclAuthorities,
                                                           Predicate<String> linkTargetExists,
                                                           boolean cleanupLinkShares, boolean cleanupOrphans) {
        Map<StaleReason, List<ShareInfoData>> result = new EnumMap<>(StaleReason.class);
        if (state == NodeState.MISSING) {
            if (cleanupOrphans && !rows.isEmpty()) {
                result.put(StaleReason.ORPHAN, new ArrayList<>(rows));
            }
            return result;
        }
        if (state == NodeState.ARCHIVED) {
            // cleaned up by ShareInfoServiceImpl.beforePurgeNode, and the node may still be restored
            return result;
        }
        for (ShareInfoData row : rows) {
            if (row.getShareStatus() != ShareStatus.SHARED || row.getShareType() == null) {
                // REJECTED rows only mark a share as hidden by its receiver
                continue;
            }
            if (row.getShareType() == ShareType.AUTHORITY) {
                if (!aclAuthorities.contains(row.getSharedWith())) {
                    result.computeIfAbsent(StaleReason.NOT_IN_ACL, r -> new ArrayList<>()).add(row);
                }
            } else if (row.getShareType() == ShareType.LINK && cleanupLinkShares) {
                if (row.getSharedWith() == null || !linkTargetExists.test(row.getSharedWith())) {
                    result.computeIfAbsent(StaleReason.LINK_TARGET_MISSING, r -> new ArrayList<>()).add(row);
                }
            }
        }
        return result;
    }

    private NodeState getNodeState(NodeRef workspaceRef) {
        if (nodeService.exists(workspaceRef)) {
            return NodeState.EXISTS;
        }
        // archived nodes keep their uuid in the archive store
        if (nodeService.exists(new NodeRef(StoreRef.STORE_REF_ARCHIVE_SPACESSTORE, workspaceRef.getId()))) {
            return NodeState.ARCHIVED;
        }
        return NodeState.MISSING;
    }

    /**
     * same authority set as Release_11_0_ShareInfos and the permission events use
     */
    private Set<String> getAllowedAuthorities(NodeRef nodeRef) {
        return permissionService.getAllSetPermissions(nodeRef).stream()
                .filter(permission -> AccessStatus.ALLOWED.equals(permission.getAccessStatus()))
                .map(AccessPermission::getAuthority)
                .collect(Collectors.toSet());
    }

    private boolean linkTargetExists(String shareNodeId) {
        return nodeService.exists(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, shareNodeId));
    }
}
