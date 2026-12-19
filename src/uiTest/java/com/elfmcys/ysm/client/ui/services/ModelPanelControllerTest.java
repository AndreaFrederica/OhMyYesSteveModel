package com.elfmcys.ysm.client.ui.services;

import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.session.client.ClientModelSession.State;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static com.elfmcys.ysm.client.ui.services.ModelPanelController.Selection.*;
import static com.elfmcys.ysm.client.ui.services.ModelPanelController.selection;
import static org.junit.jupiter.api.Assertions.*;

class ModelPanelControllerTest {
    @Test void textureNavigationWrapsAndHandlesMissingVariants() {
        var names = java.util.List.of("a", "b", "c");
        assertEquals("c", ModelPanelController.adjacentTexture(names, "a", -1));
        assertEquals("a", ModelPanelController.adjacentTexture(names, "c", 1));
        assertEquals("a", ModelPanelController.adjacentTexture(names, "missing", 1));
        assertEquals("a", ModelPanelController.adjacentTexture(java.util.List.of(), "a", -1));
    }

    @Test void modelAndTextureActionsRespectAuthority() {
        for (var state : State.values()) {
            assertEquals(NONE, selection(state, false));
        }
        assertEquals(LOCAL, selection(State.LOCAL, true));
        assertEquals(REQUEST, selection(State.ACTIVE, true));
        for (var state : Set.of(State.CLOSED, State.NEGOTIATING, State.INTRINSIC_DEFAULT_ONLY)) {
            assertEquals(NONE, selection(state, true));
        }
    }

    @Test void inPlaceCapabilityChangesInvalidatePanelSnapshot() {
        var hash = new Hash256(new byte[32]);
        var stars = new HashSet<Hash256>();
        var grants = new HashSet<>(Set.of(hash));
        var before = new ModelPanelController.Access(grants, stars, Set.of(), "zh_cn");
        grants.clear();
        stars.add(hash);
        assertTrue(before.grants().contains(hash));
        assertTrue(before.stars().isEmpty());
        assertNotEquals(before, new ModelPanelController.Access(grants, stars, Set.of(), "zh_cn"));
    }
}
