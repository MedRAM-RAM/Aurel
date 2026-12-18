package com.medram.aurelserver.services

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class QBitStateNoteTest {
    private fun note(state: String, seeds: Int = 0, leechs: Int = 0) =
        QBit.stateNote(state, JSONObject().put("num_seeds", seeds).put("num_leechs", leechs))

    @Test fun stalledWithoutPeersSaysSo() = assertEquals("Stalled: no peers yet", note("stalledDL"))

    @Test fun stalledWithPeersSaysTheySendNothing() = assertEquals("Stalled: peers send nothing", note("stalledDL", seeds = 2))

    @Test fun metadataIsNamed() = assertEquals("Fetching metadata", note("metaDL"))

    @Test fun plainDownloadingNeedsNoNote() = assertEquals("", note("downloading", seeds = 5))
}
