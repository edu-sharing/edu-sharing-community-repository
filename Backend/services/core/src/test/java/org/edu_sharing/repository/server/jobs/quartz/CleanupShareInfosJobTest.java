package org.edu_sharing.repository.server.jobs.quartz;

import org.edu_sharing.repository.server.jobs.quartz.CleanupShareInfosJob.NodeState;
import org.edu_sharing.repository.server.jobs.quartz.CleanupShareInfosJob.StaleReason;
import org.edu_sharing.service.share.ShareInfoData;
import org.edu_sharing.service.share.ShareStatus;
import org.edu_sharing.service.share.ShareType;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanupShareInfosJobTest {

    private static final String NODE = "node-1";
    private static final Predicate<String> ALL_LINKS_EXIST = id -> true;
    private static final Predicate<String> NO_LINKS_EXIST = id -> false;

    private long nextId = 1;

    private ShareInfoData row(ShareType type, ShareStatus status, String sharedWith) {
        return new ShareInfoData(nextId++, NODE, "admin", sharedWith, status, type, new Date());
    }

    @Test
    void authorityShareInAclIsKept() {
        List<ShareInfoData> rows = List.of(row(ShareType.AUTHORITY, ShareStatus.SHARED, "GROUP_A"));

        Map<StaleReason, List<ShareInfoData>> stale = CleanupShareInfosJob.findStale(rows, NodeState.EXISTS,
                Set.of("GROUP_A"), ALL_LINKS_EXIST, true, true);

        assertTrue(stale.isEmpty());
    }

    @Test
    void authorityShareNotInAclIsStale() {
        ShareInfoData kept = row(ShareType.AUTHORITY, ShareStatus.SHARED, "GROUP_A");
        ShareInfoData removed = row(ShareType.AUTHORITY, ShareStatus.SHARED, "GROUP_GONE");

        Map<StaleReason, List<ShareInfoData>> stale = CleanupShareInfosJob.findStale(List.of(kept, removed), NodeState.EXISTS,
                Set.of("GROUP_A"), ALL_LINKS_EXIST, false, true);

        assertEquals(Map.of(StaleReason.NOT_IN_ACL, List.of(removed)), stale);
    }

    @Test
    void rejectedRowIsKeptEvenIfAuthorityLeftAcl() {
        List<ShareInfoData> rows = List.of(row(ShareType.AUTHORITY, ShareStatus.REJECTED, "someUser"));

        Map<StaleReason, List<ShareInfoData>> stale = CleanupShareInfosJob.findStale(rows, NodeState.EXISTS,
                Set.of(), ALL_LINKS_EXIST, true, true);

        assertTrue(stale.isEmpty());
    }

    @Test
    void linkShareIsOnlyCheckedWhenEnabled() {
        ShareInfoData link = row(ShareType.LINK, ShareStatus.SHARED, "share-node-1");

        assertTrue(CleanupShareInfosJob.findStale(List.of(link), NodeState.EXISTS,
                Set.of(), NO_LINKS_EXIST, false, true).isEmpty());
        assertEquals(Map.of(StaleReason.LINK_TARGET_MISSING, List.of(link)), CleanupShareInfosJob.findStale(List.of(link), NodeState.EXISTS,
                Set.of(), NO_LINKS_EXIST, true, true));
        assertTrue(CleanupShareInfosJob.findStale(List.of(link), NodeState.EXISTS,
                Set.of(), ALL_LINKS_EXIST, true, true).isEmpty());
    }

    @Test
    void archivedNodeIsLeftAlone() {
        List<ShareInfoData> rows = List.of(
                row(ShareType.AUTHORITY, ShareStatus.SHARED, "GROUP_GONE"),
                row(ShareType.LINK, ShareStatus.SHARED, "share-node-1"));

        assertTrue(CleanupShareInfosJob.findStale(rows, NodeState.ARCHIVED,
                Set.of(), NO_LINKS_EXIST, true, true).isEmpty());
    }

    @Test
    void missingNodeRemovesAllRowsOnlyWhenOrphanCleanupIsEnabled() {
        List<ShareInfoData> rows = List.of(
                row(ShareType.AUTHORITY, ShareStatus.SHARED, "GROUP_A"),
                row(ShareType.AUTHORITY, ShareStatus.REJECTED, "someUser"));

        assertEquals(Map.of(StaleReason.ORPHAN, rows), CleanupShareInfosJob.findStale(rows, NodeState.MISSING,
                Set.of(), ALL_LINKS_EXIST, false, true));
        assertTrue(CleanupShareInfosJob.findStale(rows, NodeState.MISSING,
                Set.of(), ALL_LINKS_EXIST, false, false).isEmpty());
    }
}
