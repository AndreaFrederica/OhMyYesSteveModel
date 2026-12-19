package com.elfmcys.ysm.client.ui.store;

import com.elfmcys.ysm.model.catalog.client.ClientCatalogSnapshot;
import com.elfmcys.ysm.model.catalog.client.entry.ClientFailedCatalogEntry;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogAccess;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogSnapshot;
import com.elfmcys.ysm.model.catalog.source.CatalogRootKind;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.HierarchyPath;
import com.elfmcys.ysm.model.domain.ModelPackDescriptor;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ModelLibraryStoreTest {
    private static ModelLibraryStore browser() {
        var store = new ModelLibraryStore(1);
        var pack = new ModelPackDescriptor(CatalogRootKind.CUSTOM, "animals", "pets", "",
                Map.of("en_us", new ModelPackDescriptor.LocalizedText("foxes", "")), null, "", 0);
        var broken = new ClientFailedCatalogEntry(new Hash256(new byte[32]),
                new HierarchyPath("bad.ysm"), CatalogAccess.PUBLIC, "error");
        store.rebuild(new ClientCatalogSnapshot(new CatalogSnapshot(Map.of(), List.of(pack),
                CatalogSnapshot.empty().report()), List.of(broken)));
        filter(store, "");
        return store;
    }

    private static void filter(ModelLibraryStore store, String query) {
        store.filter(query, "zh_cn", Set.of(), ignored -> false, ignored -> false);
    }

    @Test void independentPanelsAndCatalogReplacement() {
        var first = browser();
        var second = browser();
        assertEquals(first.pageIdentity(), second.pageIdentity());
        first.page(100);
        assertEquals(1, first.page());
        assertInstanceOf(ModelLibraryStore.Failure.class, first.cards().getFirst());
        assertEquals(0, second.page());
        first.enterPack("animals/");
        assertEquals("", second.currentPack());
        first.rebuild(ClientCatalogSnapshot.empty());
        filter(first, "");
        assertEquals("", first.currentPack());
        assertTrue(first.cards().isEmpty());
    }

    @Test void resizeKeepsThePreviousFirstItemVisible() {
        var store = browser();
        store.page(1);
        var item = store.pageIdentity().getFirst();
        store.resizePage(2);
        assertEquals(0, store.maxPage());
        assertTrue(store.pageIdentity().contains(item));
        store.resizePage(1);
        assertEquals(1, store.maxPage());
        assertThrows(IllegalArgumentException.class, () -> store.resizePage(0));
    }

    @Test void localizedPackSearchAndFilterClamp() {
        var store = browser();
        store.page(1);
        filter(store, "#foxes");
        assertEquals(0, store.page());
        var pack = assertInstanceOf(ModelLibraryStore.Pack.class, store.cards().getFirst());
        assertEquals("animals/", pack.descriptor().hierarchy());
        store.category(ModelLibraryStore.Category.STAR);
        filter(store, "");
        assertTrue(store.cards().isEmpty());
    }
}
