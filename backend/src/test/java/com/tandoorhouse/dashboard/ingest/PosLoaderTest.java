package com.tandoorhouse.dashboard.ingest;

import com.tandoorhouse.dashboard.AppProps;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Pure-logic tests (no database): order-type normalisation, guest-phone privacy, row parsing. */
class PosLoaderTest {
    private final PosLoader loader = new PosLoader(null, new AppProps("America/Chicago", List.of(), "secret-secret-secret-secret-secret!", 12, "", "", false, "", "", 0, 300, "k"));

    @Test void orderTypeMergesSpellingVariantsOnly() {
        assertEquals("Carryout", PosLoader.orderType("CarryOut"));
        assertEquals("Carryout", PosLoader.orderType("Carryout"));
        assertEquals("Open Table", PosLoader.orderType("OpenTable"));
        assertEquals("Open Table", PosLoader.orderType("Open Table"));
        assertEquals("DR", PosLoader.orderType("DR"));                       // meaning unknown: never guessed
        assertEquals("Carryout Ticket", PosLoader.orderType("Carryout Ticket"));
        assertEquals("Unspecified", PosLoader.orderType(""));
    }

    @Test void phoneNumbersAreHashedAndPlaceholdersIgnored() {
        String[] a = loader.phone("(847) 702-1006"), b = loader.phone("8477021006"), c = loader.phone("1-847-702-1006");
        assertNotNull(a[0]); assertEquals(16, a[0].length()); assertEquals("1006", a[1]);
        assertArrayEquals(a, b); assertArrayEquals(a, c);                     // same guest however it was typed
        assertFalse(a[0].contains("847702"));                                 // the number itself is not recoverable from the id
        assertNull(loader.phone("1231231234")[0]);                            // POS test placeholder
        assertNull(loader.phone("9")[0]); assertNull(loader.phone("")[0]); assertNull(loader.phone("0000000000")[0]);
    }
}
