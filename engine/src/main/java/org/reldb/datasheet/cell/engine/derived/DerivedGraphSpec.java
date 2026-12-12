package org.reldb.datasheet.cell.engine.derived;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Graphical "icons-on-strings" relational algebra definition modeled on Rel / KNIME
 * and Date &amp; Darwen's relational operators.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record DerivedGraphSpec(
        @JsonProperty("nodes") List<GraphNode> nodes,
        @JsonProperty("edges") List<GraphEdge> edges,
        @JsonProperty("outputNodeId") String outputNodeId) {

    public enum NodeOp {
        /** Base relation / datasource table input. */
        RELATION,
        /** Selection / WHERE filter (sigma). */
        RESTRICT,
        /** Projection / attribute subset or ALL BUT (pi). */
        PROJECT,
        /** Attribute rename (rho). */
        RENAME,
        /** Attribute extension / computed columns (EXTEND). */
        EXTEND,
        /** Grouping &amp; summarization (SUMMARIZE BY ...). */
        SUMMARIZE,
        /** Relational Join (NATURAL, INNER, LEFT, CROSS). */
        JOIN,
        /** Semijoin (R1 MATCHING R2). */
        MATCHING,
        /** Antisemijoin (R1 NOT MATCHING R2). */
        NOT_MATCHING,
        /** Set Union (R1 UNION R2). */
        UNION,
        /** Set Intersection (R1 INTERSECT R2). */
        INTERSECT,
        /** Set Difference (R1 MINUS R2). */
        MINUS,
        /** Presentation ordering / LIMIT. */
        ORDER
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GraphNode(
            @JsonProperty("id") String id,
            @JsonProperty("op") NodeOp op,
            @JsonProperty("label") String label,
            @JsonProperty("x") double x,
            @JsonProperty("y") double y,
            @JsonProperty("params") Map<String, Object> params) {

        @JsonCreator
        public GraphNode {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("Graph node id must not be blank");
            }
            if (op == null) {
                throw new IllegalArgumentException("Graph node op must not be null");
            }
            id = id.trim();
            label = (label == null || label.isBlank()) ? null : label.trim();
            params = params == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(params));
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GraphEdge(
            @JsonProperty("id") String id,
            @JsonProperty("fromNodeId") String fromNodeId,
            @JsonProperty("fromPort") String fromPort,
            @JsonProperty("toNodeId") String toNodeId,
            @JsonProperty("toPort") String toPort) {

        @JsonCreator
        public GraphEdge {
            if (fromNodeId == null || fromNodeId.isBlank() || toNodeId == null || toNodeId.isBlank()) {
                throw new IllegalArgumentException("Graph edge endpoints must not be blank");
            }
            fromNodeId = fromNodeId.trim();
            toNodeId = toNodeId.trim();
            fromPort = (fromPort == null || fromPort.isBlank()) ? "out" : fromPort.trim();
            toPort = (toPort == null || toPort.isBlank()) ? "in" : toPort.trim();
            id = (id == null || id.isBlank()) ? (fromNodeId + ":" + fromPort + "->" + toNodeId + ":" + toPort) : id.trim();
        }
    }

    @JsonCreator
    public DerivedGraphSpec {
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        edges = edges == null ? List.of() : List.copyOf(edges);
        outputNodeId = (outputNodeId == null || outputNodeId.isBlank()) ? null : outputNodeId.trim();
    }
}
