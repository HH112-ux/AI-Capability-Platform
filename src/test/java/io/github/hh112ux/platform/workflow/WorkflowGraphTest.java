package io.github.hh112ux.platform.workflow;

import java.util.List;

import io.github.hh112ux.platform.common.ApiException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowGraphTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void onlyExactStringMatchTakesFirstBranch() {
        var route = new WorkflowGraph.Stage("route", List.of("ocr", "parse"), "kind", "scan");
        var input = mapper.createObjectNode().put("kind", "scan");
        assertTrue(route.selected("ocr", input));
        assertFalse(route.selected("parse", input));
        input.put("kind", "SCAN");
        assertFalse(route.selected("ocr", input));
        assertTrue(route.selected("parse", input));
        input.put("kind", 1);
        assertThrows(ApiException.class, () -> route.selected("parse", input));
    }

    @Test
    void parallelHasNoInputPredicate() {
        var join = new WorkflowGraph.Stage("join", List.of("aa", "bb", "cc"), null, null);
        for (String key : join.branches()) assertTrue(join.selected(key, mapper.createObjectNode()));
    }
}
