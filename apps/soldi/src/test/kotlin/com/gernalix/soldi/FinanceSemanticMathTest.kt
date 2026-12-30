package com.gernalix.soldi

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceSemanticMathTest {
    @Test
    fun embeddingRoundTripAndCosineRankingAreStable() {
        val original = floatArrayOf(0.1f, -0.2f, 0.3f, 0.4f)
        val decoded = FinanceSemanticMath.decode(FinanceSemanticMath.encode(original))
        assertArrayEquals(original, decoded, 0f)

        val query = FinanceSemanticMath.normalize(floatArrayOf(1f, 0f, 0f))
        val near = FinanceSemanticMath.normalize(floatArrayOf(0.95f, 0.1f, 0f))
        val far = FinanceSemanticMath.normalize(floatArrayOf(0.1f, 0.9f, 0f))
        assertTrue(FinanceSemanticMath.cosine(query, near) > FinanceSemanticMath.cosine(query, far))
        assertEquals(1f, FinanceSemanticMath.cosine(query, query), 0.0001f)
    }

    @Test fun rankOnlyAvailableImagesAndLimitByQueryType() {
        val photos=List(55){n->Attachment(n.toString(),"p",null,"original$n","Item","image/png",5)}
        val vectors=photos.drop(1).associate{it.id to floatArrayOf(1f,0f)}+
            mapOf("2" to floatArrayOf(0f,1f),"4" to floatArrayOf(Float.NaN,0f),"5" to floatArrayOf(1f))
        val matches=visualMatches(floatArrayOf(1f,0f),photos,vectors,true)
        assertEquals(10,matches.size)
        assertTrue(matches.none { it.photo.id in setOf("0","2","4","5") })
        assertEquals(40,visualMatches(floatArrayOf(1f,0f),photos,vectors,false).size)
        assertTrue(visualMatches(floatArrayOf(-1f,0f),photos,vectors,true).isEmpty())
    }
}
