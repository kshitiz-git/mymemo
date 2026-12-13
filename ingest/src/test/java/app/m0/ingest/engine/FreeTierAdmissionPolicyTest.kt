package app.m0.ingest.engine

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FreeTierAdmissionPolicyTest {

    @Test
    fun `free tier permits a new document until the hundredth active imported document`() {
        assertTrue(
            FreeTierAdmissionPolicy.permitsDiscovery(
                hasExistingSha = false,
                activeImportedDocumentCount = 99,
                hasVerifiedProEntitlement = false
            )
        )
    }

    @Test
    fun `free tier blocks a genuinely new document once one hundred active imported documents exist`() {
        assertFalse(
            FreeTierAdmissionPolicy.permitsDiscovery(
                hasExistingSha = false,
                activeImportedDocumentCount = 100,
                hasVerifiedProEntitlement = false
            )
        )
    }

    @Test
    fun `same sha rediscovery remains allowed at the free tier cap`() {
        assertTrue(
            FreeTierAdmissionPolicy.permitsDiscovery(
                hasExistingSha = true,
                activeImportedDocumentCount = 100,
                hasVerifiedProEntitlement = false
            )
        )
    }

    @Test
    fun `verified pro entitlement removes the discovery cap`() {
        assertTrue(
            FreeTierAdmissionPolicy.permitsDiscovery(
                hasExistingSha = false,
                activeImportedDocumentCount = 1000,
                hasVerifiedProEntitlement = true
            )
        )
    }
}
