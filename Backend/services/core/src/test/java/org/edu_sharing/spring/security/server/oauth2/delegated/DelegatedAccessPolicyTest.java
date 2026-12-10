package org.edu_sharing.spring.security.server.oauth2.delegated;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class DelegatedAccessPolicyTest {

    private static final String NODE = "6a7f8c9e-1111-2222-3333-444455556666";
    private static final String HOME = "repo-app-1";
    private static final List<String> READ = List.of("read");
    private static final List<String> READ_WRITE = List.of("read", "write");
    private static final String REST = "/rest/node/v1/nodes/-home-/" + NODE;

    private final DelegatedAccessPolicy underTest = new DelegatedAccessPolicy(HOME);

    record Case(String name, String method, String path, String query, List<String> actions, boolean allowed) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static Arguments c(String name, String method, String path, String query, List<String> actions, boolean allowed) {
        return Arguments.of(new Case(name, method, path, query, actions, allowed));
    }

    static Stream<Arguments> cases() {
        return Stream.of(
                c("read metadata", "GET", REST + "/metadata", null, READ, true),
                c("read metadata with propertyFilter", "GET", REST + "/metadata", "propertyFilter=-all-&version=-1", READ, true),
                c("read metadata, node id percent encoded", "GET", "/rest/node/v1/nodes/-home-/6a7f8c9e%2D1111-2222-3333-444455556666/metadata", null, READ, true),
                c("download", "GET", "/eduservlet/download", "nodeId=" + NODE, READ, true),
                c("download with home repository", "GET", "/eduservlet/download", "nodeId=" + NODE + "&repositoryId=-home-", READ, true),
                c("download with the app id", "GET", "/eduservlet/download", "nodeId=" + NODE + "&repositoryId=" + HOME, READ, true),
                c("write text content", "POST", REST + "/textContent", "mimetype=text/plain&versionComment=x", READ_WRITE, true),
                c("write content", "POST", REST + "/content", "mimetype=text%2Fplain", READ_WRITE, true),
                c("write content without query", "POST", REST + "/content", null, READ_WRITE, true),

                c("foreign node, metadata", "GET", "/rest/node/v1/nodes/-home-/other/metadata", null, READ, false),
                c("foreign node, download", "GET", "/eduservlet/download", "nodeId=other", READ, false),
                c("download without node", "GET", "/eduservlet/download", null, READ, false),
                c("download with nodeIds", "GET", "/eduservlet/download", "nodeId=" + NODE + "&nodeIds=a,b", READ, false),
                c("download with two nodeId", "GET", "/eduservlet/download", "nodeId=" + NODE + "&nodeId=other", READ, false),
                c("download of a foreign repository", "GET", "/eduservlet/download", "nodeId=" + NODE + "&repositoryId=remote", READ, false),
                c("metadata of a foreign repository", "GET", "/rest/node/v1/nodes/remote/" + NODE + "/metadata", null, READ, false),
                c("write with a read only token", "POST", REST + "/textContent", "mimetype=text/plain", READ, false),
                c("write content with a read only token", "POST", REST + "/content", null, READ, false),
                c("read text content", "GET", REST + "/textContent", null, READ_WRITE, false),
                c("secured metadata", "GET", REST + "/metadata/secured", null, READ, false),
                c("change metadata", "POST", REST + "/metadata", null, READ_WRITE, false),
                c("put metadata", "PUT", REST + "/metadata", null, READ_WRITE, false),
                c("delete the node", "DELETE", REST, null, READ_WRITE, false),
                c("lock", "POST", REST + "/lock", null, READ_WRITE, false),
                c("unlock", "POST", REST + "/unlock", null, READ_WRITE, false),
                c("who am i", "GET", "/rest/iam/v1/people/-home-/-me-", null, READ_WRITE, false),
                c("graphql", "POST", "/graphql", null, READ_WRITE, false),
                c("preview", "GET", "/preview", "nodeId=" + NODE, READ_WRITE, false),
                c("write with an unknown query parameter", "POST", REST + "/textContent", "mimetype=a&other=b", READ_WRITE, false),
                c("metadata with a trailing segment", "GET", REST + "/metadata/x", null, READ, false),
                c("metadata with a trailing slash", "GET", REST + "/metadata/", null, READ, false),
                c("download with a trailing slash", "GET", "/eduservlet/download/", "nodeId=" + NODE, READ, false),
                c("encoded slash in the node", "GET", "/rest/node/v1/nodes/-home-/a%2Fb/metadata", null, READ, false),
                c("encoded backslash", "GET", "/rest/node/v1/nodes/-home-/a%5Cb/metadata", null, READ, false),
                c("dot dot", "GET", "/rest/node/v1/nodes/-home-/../-home-/" + NODE + "/metadata", null, READ, false),
                c("encoded dot dot", "GET", "/rest/node/v1/nodes/-home-/%2e%2e/-home-/" + NODE + "/metadata", null, READ, false),
                c("empty segment", "GET", "/rest/node/v1/nodes/-home-//" + NODE + "/metadata", null, READ, false),
                c("path parameter", "GET", REST + ";x=y/metadata", null, READ, false),
                c("node with a suffix", "GET", REST + "x/metadata", null, READ, false),
                c("node in another case", "GET", "/rest/node/v1/nodes/-home-/" + NODE.toUpperCase() + "/metadata", null, READ, false),
                c("no actions", "GET", REST + "/metadata", null, List.of(), false),
                c("write only", "GET", REST + "/metadata", null, List.of("write"), false),
                c("context path left in", "GET", "/edu-sharing" + REST + "/metadata", null, READ, false),
                c("without leading slash", "GET", "rest/node/v1/nodes/-home-/" + NODE + "/metadata", null, READ, false));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void decidesAsTheTableSays(Case testCase) {
        // Arrange
        Map<String, List<String>> query = DelegatedAccessPolicy.parseQuery(testCase.query());

        // Act
        boolean allowed = underTest.isAllowed(testCase.method(), testCase.path(), query, NODE, testCase.actions());

        // Assert
        assertEquals(testCase.allowed(), allowed, testCase.name());
    }

    @Test
    void refusesWithoutANodeOrWithAnUndecodableQuery() {
        // Arrange
        Map<String, List<String>> query = DelegatedAccessPolicy.parseQuery(null);

        // Act
        boolean noNode = underTest.isAllowed("GET", REST + "/metadata", query, null, READ);
        boolean blankNode = underTest.isAllowed("GET", REST + "/metadata", query, " ", READ);
        boolean brokenQuery = underTest.isAllowed("GET", REST + "/metadata", DelegatedAccessPolicy.parseQuery("a=%zz"), NODE, READ);

        // Assert
        assertFalse(noNode);
        assertFalse(blankNode);
        assertFalse(brokenQuery);
    }
}
