package org.edu_sharing.service.tracking;

import lombok.RequiredArgsConstructor;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.StoreRef;
import org.apache.commons.lang.StringUtils;
import org.apache.ibatis.session.SqlSession;
import org.edu_sharing.alfresco.service.ConnectionDBAlfresco;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.service.mediacenter.MediacenterService;
import org.edu_sharing.service.permission.PermissionService;
import org.edu_sharing.service.tracking.ibatis.*;
import org.edu_sharing.service.tracking.model.StatisticEntry;
import org.edu_sharing.service.tracking.model.StatisticEntryNode;
import org.edu_sharing.service.tracking.statistics.ActivityStatisticsConfig;
import org.jetbrains.annotations.NotNull;
import org.postgresql.util.PSQLException;
import org.springframework.stereotype.Service;

import java.lang.reflect.InvocationTargetException;
import java.sql.Date;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
public class ActivityStatisticService {
    private static final Map<String, FieldDescription> EXISTING_FIELDS = Stream.of(
            new FieldDescription("node_id", false, false),
            new FieldDescription("node_uuid", false, false),
            new FieldDescription("authority", false, false),
            new FieldDescription("time", false, false),
            new FieldDescription("type", false, false),
            new FieldDescription("data", false, true),
            new FieldDescription("node_version", false, false),
            new FieldDescription("authority_organization", true, false),
            new FieldDescription("authority_mediacenter", true, false),
            new FieldDescription("original_node_uuid", false, false),
            new FieldDescription("license", false, false),
            new FieldDescription("shared_with_mediacenters", true, false)
    ).collect(Collectors.toMap(FieldDescription::getName, x -> x));


    @Value
    private static class FieldDescription {
        String name;
        boolean array;
        boolean json;
    }

    public static final String SESSION_AUTHORITY_MEDIACENTERS = "SESSION_AUTHORITY_MEDIACENTERS";
    public static final String SESSION_AUTHORITY_ORGANIZATIONS = "SESSION_AUTHORITY_ORGANIZATIONS";

    public static String TRACKING_NODE_TABLE_ID = "edu_tracking_node";
    public static String TRACKING_USER_TABLE_ID = "edu_tracking_user";


    //language=postgresql
    public static String TRACKING_STATISTICS_CUSTOM_GROUPING = "SELECT type,COUNT(*) :fields from :table as tracking" +
            " WHERE time BETWEEN ? AND ? AND (:filter)" +
            " GROUP BY type :grouping" +
            " ORDER BY count DESC";

    //language=postgresql
    public static String TRACKING_STATISTICS_USER = "SELECT authority,authority_organization,authority_mediacenter,time as date,type,COUNT(*) :fields from edu_tracking_user as tracking" +
            " WHERE time BETWEEN ? AND ? AND (:filter)" +
            " GROUP BY authority,authority_organization,authority_mediacenter,time,type :grouping" +
            " ORDER BY date" +
            " LIMIT 100";

    //language=postgresql
    public static String TRACKING_STATISTICS_NODE = "SELECT node_uuid as node,authority,authority_organization,authority_mediacenter,time as date,type,COUNT(*) :fields from " + TRACKING_NODE_TABLE_ID + " as tracking" +
            //" LEFT JOIN alf_node_properties as props ON (tracking.node_id=props.node_id and props.qname_id=28)" +
            " WHERE time BETWEEN ? AND ? AND (:filter)" +
            " GROUP BY node,authority,authority_organization,authority_mediacenter,time,type :grouping" +
            " ORDER BY date" +
            " LIMIT 100";

    //language=postgresql
    public static String TRACKING_STATISTICS_NODE_GROUPED = "SELECT COALESCE(original_node_uuid, node_uuid) as node,type,COUNT(*) :fields from " + TRACKING_NODE_TABLE_ID + " as tracking" +
            " WHERE time BETWEEN ? AND ? AND (:filter)" +
            " GROUP BY node,type :grouping" +
            " ORDER BY count DESC";

    //language=postgresql
    public static String TRACKING_STATISTICS_NODE_SINGLE = "SELECT type,COUNT(*) from " + TRACKING_NODE_TABLE_ID + " as tracking" +
            " WHERE node_uuid = ? AND time BETWEEN ? AND ?" +
            " GROUP BY type" +
            " ORDER BY count DESC";

    //language=postgresql
    public static String TRACKING_STATISTICS_NODE_ARRAY = "SELECT COALESCE(original_node_uuid, node_uuid) as node_uuid_final, type, COUNT(*) as count :fields from " + TRACKING_NODE_TABLE_ID + " as tracking" +
            " WHERE time BETWEEN ? AND ? AND (? OR ARRAY[?] <@ authority_mediacenter) AND COALESCE(original_node_uuid, node_uuid) = ANY(?)" +
            " GROUP BY node_uuid_final, type" +
            " ORDER BY count DESC";

    //language=postgresql
    public static String TRACKING_STATISTICS_NODE_MEDIACENTER = "SELECT COALESCE(original_node_uuid, node_uuid) as node_uuid_final, type,COUNT(*) :fields from " + TRACKING_NODE_TABLE_ID + " as tracking" +
            " WHERE (ARRAY[?] <@ authority_mediacenter) AND time BETWEEN ? AND ? AND ARRAY_LENGTH(authority_mediacenter, 1) = 1" +
            " GROUP BY node_uuid_final, type" +
            " ORDER BY count DESC";

    //language=postgresql
    public static String TRACKING_STATISTICS_DAILY = "SELECT type,COUNT(*),TO_CHAR(time,'yyyy-mm-dd') as date :fields from :table as tracking" +
            " WHERE time BETWEEN ? AND ? AND (:filter)" +
            " GROUP BY type,date :grouping" +
            " ORDER BY date";

    //language=postgresql
    public static String TRACKING_STATISTICS_MONTHLY = "SELECT type,COUNT(*),TO_CHAR(time,'yyyy-mm') as date :fields from :table as tracking" +
            " WHERE time BETWEEN ? AND ? AND (:filter)" +
            " GROUP BY type,date :grouping" +
            " ORDER BY date";

    //language=postgresql
    public static String TRACKING_STATISTICS_YEARLY = "SELECT type,COUNT(*),TO_CHAR(time,'yyyy') as date :fields from :table as tracking" +
            " WHERE time BETWEEN ? AND ? AND (:filter)" +
            " GROUP BY type,date :grouping" +
            " ORDER BY date";

    private final ActivityStatisticsConfig config;
    private final PermissionService permissionService;
    private final NodeTrackingMapper nodeTrackingMapper;
    private final UserTrackingMapper userTrackingMapper;
    private final ActivityStatisticsUtil activityStatisticsUtil;
    private final MediacenterService mediacenterService;


    public List<String> getAlteredNodes(java.util.Date from,  java.util.Date to) {
        try (SqlSession session = new ConnectionDBAlfresco().getSqlSessionFactoryBean().openSession()) {
            return session.getMapper(NodeTrackingMapper.class)
                    .eduAlteredNodes(from, to)
                    .stream()
                    .map(NodeResult::getNodeid)
                    .collect(Collectors.toList());
        }
    }

    public List<NodeData> getNodeData(String nodeId, java.util.Date from) {
        try (SqlSession session = new ConnectionDBAlfresco().getSqlSessionFactoryBean().openSession()) {
            return session.getMapper(NodeTrackingMapper.class).
                    eduNodeData(nodeId, "YYYY-MM-DD", from);
        }
    }

    public List<StatisticEntry> getUserStatistics(GroupingType type, java.util.Date dateFrom, java.util.Date dateTo, String mediacenter, List<String> additionalFields, List<String> groupFields, Map<String, String> filters) throws Throwable {
        ConnectionDBAlfresco dbAlf = new ConnectionDBAlfresco();
        Connection con = null;
        PreparedStatement statement = null;
        try {
            con = dbAlf.getConnection();
            List<StatisticEntry> result = initList(StatisticEntry.class, type, dateFrom, dateTo);
            String query = getQuery(type, TRACKING_USER_TABLE_ID, mediacenter, additionalFields, groupFields, filters);
            statement = con.prepareStatement(query);
            int index = 1;
            statement.setTimestamp(index++, Timestamp.valueOf(dateFrom.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));
            statement.setTimestamp(index++, Timestamp.valueOf(dateTo.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));
            if (mediacenter != null && !mediacenter.isEmpty()) {
                statement.setString(index++, mediacenter);
            }
            if (filters != null && !filters.isEmpty()) {
                for (String value : filters.values()) {
                    statement.setString(index++, value);
                }
            }
            ResultSet resultSet = statement.executeQuery();
            while (resultSet.next()) {
                StatisticEntry entry = new StatisticEntry();
                boolean grouping = !type.equals(GroupingType.None);
                mapResult(resultSet.getString("type"), additionalFields, groupFields, resultSet, entry, mediacenter);

                if (result.contains(entry) && grouping) {
                    entry = result.get(result.indexOf(entry));
                }
                entry.getCounts().put(resultSet.getString("type"), resultSet.getInt("count"));
                if (!result.contains(entry) || !grouping) {
                    result.add(entry);
                }
            }
            Collections.sort(result);
            return result;
        } finally {
            dbAlf.cleanUp(con, statement);
        }
    }

    private void mapResult(String type, List<String> additionalFields, List<String> groupFields, ResultSet resultSet, StatisticEntry entry, String mediacenter) throws SQLException {
        setAuthorityFromResult(resultSet, entry, mediacenter);
        if (additionalFields != null && !additionalFields.isEmpty()) {
            mapAdditionalFields(type, additionalFields, resultSet, entry, mediacenter);
        }
        try {
            entry.setDate(resultSet.getString("date"));
        } catch (PSQLException e) {
            // ignore, some queries don't have a date field
        }
        if (groupFields != null && !groupFields.isEmpty()) {
            for (String field : groupFields) {
                entry.getFields().put(field, resultSet.getString(field));
            }
        }
    }

    private static void mapAdditionalFields(String type, List<String> additionalFields, ResultSet resultSet, StatisticEntry entry, String mediacenter) throws SQLException {
        for (String field : additionalFields) {

            Map<String, Map<String, Map<String, Long>>> groups = entry.getGroups();
            Map<String, Map<String, Long>> current = groups.get(type);
            if (current == null) {
                current = new HashMap<>();
            }
            Map<String, Long> counted = getArrayAggToCounts((String[]) resultSet.getArray(field).getArray());
            if (field.equals("authority_mediacenter") && mediacenter != null) {
                counted = counted.entrySet().stream().filter(
                        e -> mediacenter.equals(e.getKey())
                ).collect(HashMap::new, (m, v) -> m.put(v.getKey(), v.getValue()), HashMap::putAll);
            }
            current.put(field, counted);
            groups.put(type, current);
        }
    }

    @NotNull
    private static Map<String, Long> getArrayAggToCounts(String[] arrayAgg) {
        // the sql field will add each property to an array like 1,2,1,3
        // we will map it to {1:2,2:1,3:1}
        return new HashMap<>(Arrays.stream(arrayAgg).map((a) -> a == null ? "" : a)
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting())));
    }

    public List<StatisticEntryNode> getNodeStatisics(GroupingType type, java.util.Date dateFrom, java.util.Date dateTo, String mediacenter, List<String> additionalFields, List<String> groupFields, Map<String, String> filters) throws Throwable {
        ConnectionDBAlfresco dbAlf = new ConnectionDBAlfresco();
        Connection con = null;
        PreparedStatement statement = null;
        try {
            con = dbAlf.getConnection();
            List<StatisticEntryNode> result = initList(StatisticEntryNode.class, type, dateFrom, dateTo);
            String query = getQuery(type, TRACKING_NODE_TABLE_ID, mediacenter, additionalFields, groupFields, filters);
            statement = con.prepareStatement(query);
            int index = 1;
            statement.setTimestamp(index++, Timestamp.valueOf(dateFrom.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));
            statement.setTimestamp(index++, Timestamp.valueOf(dateTo.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));
            if (mediacenter != null && !mediacenter.isEmpty()) {
                statement.setString(index++, mediacenter);
            }
            if (filters != null && !filters.isEmpty()) {
                for (String value : filters.values()) {
                    statement.setString(index++, value);
                }
            }
            ResultSet resultSet = statement.executeQuery();
            while (resultSet.next()) {
                StatisticEntryNode entry = new StatisticEntryNode();
                boolean grouping = !type.equals(GroupingType.None) || groupFields != null && !groupFields.isEmpty();
                if (type.equals(GroupingType.Node)) {
                    entry.setNode(resultSet.getString("node"));
                } else {
                    if (!grouping) {
                        entry.setNode(resultSet.getString("node"));
                    }
                }
                // filter nodes which are not associated with this media center
                if (entry.getNode() != null && mediacenter != null && !mediacenter.isEmpty()) {
                    if (!isPartOfMediacenter(mediacenter, entry.getNode())) {
                        continue;
                    }
                }

                mapResult(resultSet.getString("type"), additionalFields, groupFields, resultSet, entry, mediacenter);

                if (result.contains(entry) && grouping) {
                    entry = result.get(result.indexOf(entry));
                }
                entry.getCounts().put(resultSet.getString("type"), resultSet.getInt("count"));
                if (!result.contains(entry) || !grouping) {
                    result.add(entry);
                }
            }
            Collections.sort(result);
            return result;
        } finally {
            dbAlf.cleanUp(con, statement);
        }
    }

    private boolean isPartOfMediacenter(String mediacenter, String nodeId) {
        List<String> readPermissions = Arrays.asList(
                CCConstants.PERMISSION_READ,
                CCConstants.PERMISSION_READ_ALL,
                CCConstants.PERMISSION_CONSUMER
        );
        return AuthenticationUtil.runAsSystem(
                () -> permissionService
                        .getExplicitPermissionsForAuthority(nodeId, mediacenterService.getMediacenterProxyGroup(mediacenter))
                        .stream().anyMatch(readPermissions::contains)
        );
    }

    /**
     * fechtes the counts for each event type for the given node, while the date must be between the given dates
     * If both dates are null, it will take the values across all dates
     */
    public StatisticEntry getSingleNodeData(NodeRef node, java.util.Date dateFrom, java.util.Date dateTo) throws Throwable {
        ConnectionDBAlfresco dbAlf = new ConnectionDBAlfresco();
        Connection con = null;
        PreparedStatement statement = null;
        try {
            con = dbAlf.getConnection();
            String query = TRACKING_STATISTICS_NODE_SINGLE;
            statement = con.prepareStatement(query);
            int index = 1;
            statement.setString(index++, node.getId());
            if (dateFrom == null)
                dateFrom = new java.util.Date(0);
            statement.setTimestamp(index++, Timestamp.valueOf(dateFrom.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));
            if (dateTo == null)
                dateTo = new java.util.Date();
            statement.setTimestamp(index++, Timestamp.valueOf(dateTo.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));
            ResultSet resultSet = statement.executeQuery();
            StatisticEntry entry = new StatisticEntry();
            while (resultSet.next()) {
                entry.getCounts().put(resultSet.getString("type"), resultSet.getInt("count"));
            }
            return entry;
        } catch (Throwable t) {
            throw t;
        } finally {
            dbAlf.cleanUp(con, statement);
        }
    }

    /**
     * Retrieves a mapping of NodeRef objects to their associated StatisticEntry objects,
     * containing statistical data filtered by a date range and optional additional fields.
     *
     * @param nodes a list of NodeRef objects that represent the nodes to fetch data for. Use the nodeIds of the originals only!
     * @param dateFrom the start date for the data range filter; uses epoch time if null
     * @param dateTo the end date for the data range filter; uses the current date if null
     * @param additionalFields a list of additional fields to include in the statistics; can be null or empty
     * @param mediacenter a string used as a filter parameter; can be empty or null to skip filtering
     * @return a map where each key is a NodeRef and the corresponding value is a StatisticEntry containing the statistical data
     * @throws Throwable if any exception occurs during the database operation or data processing
     */
    public Map<NodeRef, StatisticEntry> getListNodeData(List<NodeRef> nodes, java.util.Date dateFrom, java.util.Date dateTo, List<String> additionalFields, String mediacenter) throws Throwable {
        ConnectionDBAlfresco dbAlf = new ConnectionDBAlfresco();
        Connection con = null;
        PreparedStatement statement = null;
        Map<NodeRef, StatisticEntry> data = new HashMap<>();
        nodes.forEach(ref -> {
            data.put(ref, new StatisticEntry());
        });
        try {
            con = dbAlf.getConnection();
            String query = TRACKING_STATISTICS_NODE_ARRAY;
            String fields = "";
            if (additionalFields != null && !additionalFields.isEmpty()) {
                fields = "," + StringUtils.join(additionalFields.stream().map(f -> "ARRAY_AGG(" + makeDbField(f, true) + ") as " + f).collect(Collectors.toList()), ",");
            }
            query = query.replace(":fields", fields);
            statement = con.prepareStatement(query);
            int index = 1;
            if (dateFrom == null) {
                dateFrom = new java.util.Date(0);
            }
            statement.setTimestamp(index++, Timestamp.valueOf(dateFrom.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));
            if (dateTo == null) {
                dateTo = new java.util.Date();
            }
            statement.setTimestamp(index++, Timestamp.valueOf(dateTo.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));
            statement.setBoolean(index++, StringUtils.isBlank(mediacenter));
            statement.setString(index++, mediacenter);
            statement.setArray(index++, con.createArrayOf("text", nodes.stream().map(NodeRef::getId).toArray()));

            ResultSet resultSet = statement.executeQuery();
            while (resultSet.next()) {
                NodeRef nodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, resultSet.getString("node_uuid_final"));
                String event = resultSet.getString("type");
                data.get(nodeRef).getCounts().put(event, resultSet.getInt("count"));
                if (additionalFields != null && !additionalFields.isEmpty()) {
                    mapAdditionalFields(event, additionalFields, resultSet, data.get(nodeRef), mediacenter);
                }
            }
            return data;
        } finally {
            dbAlf.cleanUp(con, statement);
        }
    }

    public Map<NodeRef, StatisticEntry> getListNodeDataByMediacenter(String mediacenter, java.util.Date dateFrom, java.util.Date dateTo, List<String> additionalFields) throws Throwable {
        ConnectionDBAlfresco dbAlf = new ConnectionDBAlfresco();
        Connection con = null;
        PreparedStatement statement = null;
        Map<NodeRef, StatisticEntry> data = new HashMap<>();
        try {
            con = dbAlf.getConnection();
            String query = TRACKING_STATISTICS_NODE_MEDIACENTER;
            String fields = "";
            if (!additionalFields.isEmpty()) {
                fields = "," + StringUtils.join(additionalFields.stream().map(f -> "ARRAY_AGG(" + makeDbField(f, true) + ") as " + f).collect(Collectors.toList()), ",");
            }
            query = query.replace(":fields", fields);
            statement = con.prepareStatement(query);
            int index = 1;
            statement.setString(index++, mediacenter);
            if (dateFrom == null) {
                dateFrom = new java.util.Date(0);
            }
            statement.setTimestamp(index++, Timestamp.valueOf(dateFrom.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));
            if (dateTo == null) {
                dateTo = new java.util.Date();
            }
            statement.setTimestamp(index++, Timestamp.valueOf(dateTo.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()));

            ResultSet resultSet = statement.executeQuery();
            while (resultSet.next()) {
                NodeRef nodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, resultSet.getString("node_uuid_final"));
                String event = resultSet.getString("type");
                if (!data.containsKey(nodeRef)) {
                    data.put(nodeRef, new StatisticEntry());
                }
                data.get(nodeRef).getCounts().put(event, resultSet.getInt("count"));
                if (!additionalFields.isEmpty()) {
                    mapAdditionalFields(event, additionalFields, resultSet, data.get(nodeRef), mediacenter);
                }
            }
            return data;
        } finally {
            dbAlf.cleanUp(con, statement);
        }
    }

    /**
     * delete all tracked data for a given user
     * This method can do nothing, depending on the configured @UserTrackingMode
     * It will only do something if the mode is NOT set to "none" or "session"
     * (in session mode the tracked authority depends on the session of the tracked user and can not be resolved afterwards)
     */
    public void deleteUserData(String username) {
        if (Arrays.asList(UserTrackingMode.none, UserTrackingMode.session).contains(config.getUserMode())) {
            log.info("User tracking is set to " + config.getUserMode() + ", deleteUserData will do nothing");
            return;
        }
        nodeTrackingMapper.deleteNodesByAuthority(activityStatisticsUtil.getTrackedUsername(username));
        userTrackingMapper.deleteNodesByAuthority(activityStatisticsUtil.getTrackedUsername(username));
    }

    /**
     * reassign all tracked data for a given user to a new user (usually a dummy)
     * This method can do nothing, depending on the configured @UserTrackingMode
     * It will only do something if the mode is NOT set to "none" or "session"
     */
    public void reassignUserData(String oldUsername, String newUsername) {
        if (Arrays.asList(UserTrackingMode.none, UserTrackingMode.session).contains(config.getUserMode())) {
            log.info("User tracking is set to " + config.getUserMode() + ", reassignUserData will do nothing");
            return;
        }

        oldUsername = activityStatisticsUtil.getTrackedUsername(oldUsername);
        newUsername = activityStatisticsUtil.getTrackedUsername(newUsername);

        nodeTrackingMapper.updateNodesWithAuthority(oldUsername, newUsername);
        userTrackingMapper.updateNodesWithAuthority(oldUsername, newUsername);
    }

    private void setAuthorityFromResult(ResultSet resultSet, StatisticEntry entry, String mediacenter) throws SQLException {
        try {
            entry.getAuthorityInfo().setAuthority(resultSet.getString("authority"));
        } catch (PSQLException ignored) {
        }
        try {
            Array orgs = resultSet.getArray("authority_organization");
            if (orgs != null) {
                entry.getAuthorityInfo().setOrganizations((String[]) orgs.getArray());
            }
        } catch (PSQLException ignored) {
        }
        try {
            Array mediacenters = resultSet.getArray("authority_mediacenter");
            if (mediacenters != null) {
                if (!StringUtils.isEmpty(mediacenter)) {
                    // filter only for the current mediacenter
                    entry.getAuthorityInfo().setMediacenters(Arrays.stream((String[]) mediacenters.getArray()).filter(mediacenter::equals).toArray(String[]::new));
                } else {
                    entry.getAuthorityInfo().setMediacenters((String[]) mediacenters.getArray());
                }
            }
        } catch (PSQLException ignored) {
        }
    }

    private <T extends StatisticEntry> List<T> initList(Class<T> clz, GroupingType type, java.util.Date dateFrom, java.util.Date dateTo) throws IllegalAccessException, InstantiationException, NoSuchMethodException, InvocationTargetException {
        long DAY_DURATION = 1000 * 60 * 60 * 24;

        List<T> list = new ArrayList<>();
        if (type.equals(GroupingType.None) || type.equals(GroupingType.Node))
            return list;

        Date date = new Date(dateFrom.getTime());
        String pattern;
        if (type.equals(GroupingType.Daily)) {
            pattern = "yyyy-MM-dd";
        } else if (type.equals(GroupingType.Monthly)) {
            pattern = "yyyy-MM";
        } else {
            pattern = "yyyy";
        }
        SimpleDateFormat dt = new SimpleDateFormat(pattern);
        while (date.getTime() < dateTo.getTime() - DAY_DURATION) {
            T obj = clz.getDeclaredConstructor().newInstance();
            obj.setDate(dt.format(date));
            if (!list.contains(obj))
                list.add(obj);
            date.setTime(date.getTime() + DAY_DURATION);
        }
        return list;
    }

    private String getQuery(GroupingType type, String table, String mediacenter, List<String> additionalFields, List<String> groupFields, Map<String, String> filters) throws SQLException {
        try {
            String prepared = null;
            switch (type) {
                case Daily -> prepared = TRACKING_STATISTICS_DAILY;
                case Monthly -> prepared = TRACKING_STATISTICS_MONTHLY;
                case Yearly -> prepared = TRACKING_STATISTICS_YEARLY;
                case Node -> prepared = TRACKING_STATISTICS_NODE_GROUPED;
                case None -> {
                    if (groupFields != null && !groupFields.isEmpty()) {
                        prepared = TRACKING_STATISTICS_CUSTOM_GROUPING;
                    } else if (table.equals(TRACKING_NODE_TABLE_ID)) {
                        prepared = TRACKING_STATISTICS_NODE;
                    } else if (table.equals(TRACKING_USER_TABLE_ID)) {
                        prepared = TRACKING_STATISTICS_USER;
                    }
                }
            }

            if (prepared == null) {
                throw new IllegalArgumentException("No statement found for tracking table " + table + " and mode " + type);
            }

            prepared = prepared.replace(":table", table);

            StringBuilder filter = new StringBuilder("true");
            StringBuilder grouping = new StringBuilder();
            StringBuilder fields = new StringBuilder();
            if (mediacenter != null && !mediacenter.isEmpty()) {
                filter.append(" AND (ARRAY[?] <@ authority_mediacenter)");
            }
            if (filters != null && !filters.isEmpty()) {
                filter.append(" AND (");
                for (Map.Entry<String, String> entry : filters.entrySet()) {
                    filter.append(" AND ");
                    filter.append(makeDbField(entry.getKey(), false)).append(" = ?");
                }
                filter.append(")");
            }
            if (groupFields != null && !groupFields.isEmpty()) {
                for (String field : groupFields) {
                    grouping.append(",").append(makeDbField(field, false));
                    fields.append(",").append(makeDbField(field, false)).append(" as ").append(field);
                }
            }
            if (additionalFields != null && !additionalFields.isEmpty()) {
                for (String field : additionalFields) {
                    fields.append(",ARRAY_AGG(").append(makeDbField(field, true)).append(") as ").append(field);
                    // if additional fields and no grouping is provided, add them to grouping otherwise there will be a postgres exception when fetching
                    // nope: it is now using ARRAY_AGG
                    //if(groupFields==null || groupFields.isEmpty()){
                    //    grouping.append(",").append(makeDbField(field));
                    //}
                }
            }
            prepared = prepared.replace(":fields", fields).replace(":filter", filter).replace(":grouping", grouping);
            log.info(prepared);
            return prepared;
        } catch (Throwable t) {
            log.error(t.getMessage(), t);
            throw t;
        }
    }

    private String makeDbField(String field, boolean useFirstIndex) {
        FieldDescription fieldDescription = EXISTING_FIELDS.get(field);
        if (fieldDescription == null) {
            if (field.toLowerCase().matches("[a-z]*[0-9]*")) {
                return "data ->> '" + field + "'";
            }
            throw new IllegalArgumentException("Fields for filter and grouping should only contain numbers and letters");
        }

        if (fieldDescription.isArray() && useFirstIndex) {
            return field + "[1]";
        }

        return field;
    }
}
