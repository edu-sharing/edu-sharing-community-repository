package org.edu_sharing.alfresco.service.config.model;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.xml.bind.annotation.XmlElement;

import java.io.Serializable;

public class DashboardSwimlaneEntry implements Serializable {
    @Schema(description = "Swimlane id: a built-in swimlane (featured-media, collections, recent-activities, shares, assignments) or one registered by a frontend extension. Unknown ids are skipped")
    @XmlElement public String id;
    @Schema(description = "Whether the swimlane is expanded initially (the user's own toggle state takes precedence)")
    @XmlElement public Boolean defaultExpanded;
}
