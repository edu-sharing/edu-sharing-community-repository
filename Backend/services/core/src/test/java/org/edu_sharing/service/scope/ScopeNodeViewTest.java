package org.edu_sharing.service.scope;

import org.edu_sharing.repository.client.tools.CCConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ScopeNodeViewTest {

    static final String OWN = "GROUP_ORG_wlo";
    static final String OTHER = "GROUP_ORG_kunde_a";
    static final String TITLE = CCConstants.getValidGlobalName("cclom:title");

    static final ScopeDefinition DEFINITION = ScopeDefinition.builder().scopeId(OWN).displayName("WLO").fields(List.of(
            ScopeField.builder().id("ccm:editorial_inventory").visibility(ScopeFieldVisibility.INTERNAL).build(),
            ScopeField.builder().id("ccm:editorial_recommendation").visibility(ScopeFieldVisibility.PUBLIC).build(),
            ScopeField.builder().id("cclom:title").visibility(ScopeFieldVisibility.PUBLIC).replaces(true).build(),
            ScopeField.builder().id("ccm:curriculum").visibility(ScopeFieldVisibility.INTERNAL).replaces(true).build())).build();

    private ScopeNodeView underTest;
    private ScopeDefinitionService definitionService;
    private Map<String, Object> nodeProps;

    @BeforeEach
    void setUp() {
        definitionService = mock(ScopeDefinitionService.class);
        when(definitionService.getDefinition(anyString())).thenReturn(Optional.empty());
        when(definitionService.getDefinition(OWN)).thenReturn(Optional.of(DEFINITION));
        when(definitionService.getDefinition(OTHER)).thenReturn(Optional.of(otherDefinition(ScopeFieldVisibility.PUBLIC)));
        underTest = new ScopeNodeView(new ScopesSettings(), mock(ScopeContextResolver.class), definitionService, mock(ScopeServiceFactory.class));
        nodeProps = new HashMap<>(Map.of(TITLE, "Originaltitel", CCConstants.NODETYPE, CCConstants.CCM_TYPE_IO));
    }

    private static ScopeDefinition otherDefinition(ScopeFieldVisibility recommendation) {
        return ScopeDefinition.builder().scopeId(OTHER).displayName("Kunde A").fields(List.of(
                ScopeField.builder().id("ccm:editorial_inventory").visibility(ScopeFieldVisibility.INTERNAL).build(),
                ScopeField.builder().id("ccm:editorial_recommendation").visibility(recommendation).build())).build();
    }

    private static Optional<ActiveScope> scope(ScopeRole role) {
        return Optional.of(ActiveScope.builder().definition(DEFINITION).role(role).build());
    }

    private static ScopeIndexData data(boolean ownPublished, boolean otherPublished) {
        return ScopeIndexData.builder().nodeId("n1").scopes(List.of(
                ScopeIndexData.Entry.builder().scopeId(OWN).published(ownPublished).properties(Map.of(
                        "ccm:editorial_inventory", List.of("accepted"),
                        "ccm:editorial_recommendation", List.of("highly_recommended"),
                        "cclom:title", List.of("Eigener Titel"),
                        "ccm:curriculum", List.of("c1", "c2"))).publicFields(List.of("ccm:editorial_recommendation")).build(),
                ScopeIndexData.Entry.builder().scopeId(OTHER).published(otherPublished).excluded(true).properties(Map.of(
                        "ccm:editorial_inventory", List.of("rejected"),
                        "ccm:editorial_recommendation", List.of("recommended"))).publicFields(List.of("ccm:editorial_recommendation")).build()
        )).build();
    }

    @Test
    void editorsSeeTheirScopeCompletelyWithEffectiveValuesAndOriginals() {
        ScopeNodeView.View view = underTest.view(scope(ScopeRole.EDITOR), data(false, false), nodeProps);

        assertEquals("Eigener Titel", view.properties().get(TITLE));
        assertEquals("c1[#]c2", view.properties().get(CCConstants.getValidGlobalName("ccm:curriculum")));
        // the given map is never modified (it may be cached)
        assertEquals("Originaltitel", nodeProps.get(TITLE));

        NodeScope own = view.scopes().get(0);
        assertEquals("WLO", own.getDisplayName());
        assertEquals(Set.of("ccm:editorial_inventory", "ccm:editorial_recommendation", "cclom:title", "ccm:curriculum"), own.getProperties().keySet());
        assertEquals(List.of("Originaltitel"), own.getOriginals().get("cclom:title"));
        // the other scope's entry is not published: invisible
        assertEquals(1, view.scopes().size());
    }

    @Test
    void anEditorialChangeUpdatesModified() {
        String modified = CCConstants.CM_PROP_C_MODIFIED;
        nodeProps.put(modified, "1000");
        nodeProps.put(modified + CCConstants.LONG_DATE_SUFFIX, "1000");
        ScopeIndexData later = ScopeIndexData.builder().nodeId("n1").scopes(List.of(
                ScopeIndexData.Entry.builder().scopeId(OWN).published(true).modified(new Date(5000)).properties(Map.of()).build())).build();

        ScopeNodeView.View view = underTest.view(scope(ScopeRole.GUEST), later, nodeProps);
        assertEquals("5000", view.properties().get(modified));
        assertEquals("5000", view.properties().get(modified + CCConstants.LONG_DATE_SUFFIX));
        assertEquals("1970-01-01T00:00:05.000Z", view.properties().get(modified + CCConstants.ISODATE_SUFFIX));
        assertEquals("1000", nodeProps.get(modified));

        // an older entry keeps the date of the node
        nodeProps.put(modified, "9000");
        nodeProps.put(modified + CCConstants.LONG_DATE_SUFFIX, "9000");
        assertEquals("9000", underTest.view(scope(ScopeRole.GUEST), later, nodeProps).properties().get(modified));
    }

    @Test
    void guestsSeePublicPropertiesOfPublishedEntriesOnly() {
        assertTrue(underTest.view(scope(ScopeRole.GUEST), data(false, false), nodeProps).scopes().isEmpty());

        ScopeNodeView.View view = underTest.view(scope(ScopeRole.GUEST), data(true, false), nodeProps);
        NodeScope own = view.scopes().get(0);
        assertEquals(Set.of("ccm:editorial_recommendation", "cclom:title"), own.getProperties().keySet());
        assertNull(own.getOriginals());
        // public replacing field is applied for guests, the internal one is not
        assertEquals("Eigener Titel", view.properties().get(TITLE));
        assertNull(view.properties().get(CCConstants.getValidGlobalName("ccm:curriculum")));
    }

    @Test
    void recommendedInTheActiveScopeIsVisibleForReadersWithoutTheInternalField() {
        ScopeIndexData recommended = ScopeIndexData.builder().nodeId("n1").scopes(List.of(
                ScopeIndexData.Entry.builder().scopeId(OWN).published(true).properties(Map.of(
                        "ccm:editorial_inventory", List.of("recommended"))).build(),
                ScopeIndexData.Entry.builder().scopeId(OTHER).published(true).properties(Map.of(
                        "ccm:editorial_inventory", List.of("recommended"),
                        "ccm:editorial_recommendation", List.of("recommended"))).publicFields(List.of("ccm:editorial_recommendation")).build()
        )).build();

        ScopeNodeView.View view = underTest.view(scope(ScopeRole.GUEST), recommended, nodeProps);
        NodeScope own = view.scopes().get(0);
        assertTrue(own.isRecommended());
        assertFalse(own.getProperties().containsKey("ccm:editorial_inventory"));
        // only the active scope says whether it recommends the node
        assertFalse(view.scopes().get(1).isRecommended());

        // accepted, but not recommended
        assertFalse(underTest.view(scope(ScopeRole.EDITOR), data(true, false), nodeProps).scopes().get(0).isRecommended());
    }

    @Test
    void otherScopesOnlyPublishedAndPublicNonReplacing() {
        ScopeNodeView.View view = underTest.view(Optional.empty(), data(true, true), nodeProps);

        // without an active scope nothing is replaced
        assertSame(nodeProps, view.properties());
        assertEquals(List.of(OWN, OTHER), view.scopes().stream().map(NodeScope::getScopeId).toList());
        for (NodeScope scope : view.scopes()) {
            assertEquals(Set.of("ccm:editorial_recommendation"), scope.getProperties().keySet(), scope.getScopeId());
            assertNull(scope.getOriginals());
        }
        assertEquals("Kunde A", view.scopes().get(1).getDisplayName());
    }

    @Test
    void aFieldThatBecameInternalIsHiddenBeforeTheReindex() {
        // the index still lists the field as public, the definition does not any longer
        when(definitionService.getDefinition(OTHER)).thenReturn(Optional.of(otherDefinition(ScopeFieldVisibility.INTERNAL)));
        ScopeNodeView.View view = underTest.view(scope(ScopeRole.EDITOR), data(false, true), nodeProps);

        assertTrue(view.scopes().stream().noneMatch(s -> s.getScopeId().equals(OTHER)));
    }

    @Test
    void editorOfOneScopeSeesOnlyPublicDataOfAnother() {
        ScopeNodeView.View view = underTest.view(scope(ScopeRole.EDITOR), data(false, true), nodeProps);

        NodeScope other = view.scopes().stream().filter(s -> s.getScopeId().equals(OTHER)).findFirst().orElseThrow();
        assertEquals(Map.of("ccm:editorial_recommendation", List.of("recommended")), other.getProperties());
    }
}
