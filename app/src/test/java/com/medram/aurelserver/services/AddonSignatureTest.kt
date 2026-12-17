package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
class AddonSignatureTest {
    private fun pair() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private fun b64(k: java.security.Key) = Base64.getEncoder().encodeToString(k.encoded)
    private fun sign(p: java.security.KeyPair, data: ByteArray) =
        Signature.getInstance("SHA256withECDSA").apply { initSign(p.private); update(data) }.sign()

    private val index = """{"addons":[{"id":"stremio-bridge","version":"1.2.3","sha256":"00"}]}""".toByteArray()

    @Test fun acceptsTheRightSignatureOnly() {
        val a = pair()
        val b = pair()
        val sig = sign(a, index)
        assertTrue(AddonSignature.verify(index, sig, listOf(b64(a.public))))
        // any trusted key may have signed it, so a key can be replaced step by step
        assertTrue(AddonSignature.verify(index, sig, listOf(b64(b.public), b64(a.public))))
        assertFalse(AddonSignature.verify(index, sig, listOf(b64(b.public))))
        // a changed index, an empty or damaged signature, and no keys are all refused
        assertFalse(AddonSignature.verify(index + " ".toByteArray(), sig, listOf(b64(a.public))))
        assertFalse(AddonSignature.verify(index, ByteArray(0), listOf(b64(a.public))))
        assertFalse(AddonSignature.verify(index, sig.copyOf(sig.size - 2), listOf(b64(a.public))))
        assertFalse(AddonSignature.verify(index, sig, emptyList()))
        assertFalse(AddonSignature.verify(index, sig, listOf("not a key")))
    }

    @Test fun keyFileIgnoresCommentsAndBlankLines() {
        assertEquals(listOf("AAA", "BBB"), AddonSignature.parseKeys("# note\n\n AAA \n#x\nBBB\n"))
        assertEquals(emptyList<String>(), AddonSignature.parseKeys("# only a comment\n"))
    }
}
