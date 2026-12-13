package app.m0.core.data.repository

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FolderSelectionRescanPolicyTest {

    @Test
    fun selectedFolderRequestsExpeditedScanAndDeselectedFolderDoesNot() {
        assertTrue(shouldExpediteFolderSelectionScan(true))
        assertFalse(shouldExpediteFolderSelectionScan(false))
    }
}
