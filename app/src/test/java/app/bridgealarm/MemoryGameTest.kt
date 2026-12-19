package app.bridgealarm

import org.junit.Assert.*
import org.junit.Test

class MemoryGameTest {
    @Test
    fun everyGameContainsBothCharactersAndThreeDistinctPairs() {
        repeat(100) {
            val deck = memoryDeck()
            assertEquals(6, deck.size)
            assertTrue(deck.any { it % 2 == 0 })
            assertTrue(deck.any { it % 2 == 1 })
            val pairs = deck.groupBy { it }.values
            assertEquals(3, pairs.size)
            assertTrue(pairs.all { it.size == 2 })
            var turn = MemoryTurn()
            for (face in deck.distinct()) {
                turn = turn.reveal(deck, deck.indexOf(face)).reveal(deck, deck.lastIndexOf(face))
            }
            assertTrue(turn.solved)
            assertEquals(turn, turn.reveal(deck, 0))
        }
    }

    @Test
    fun mismatchLocksInputAndNeverExposesAnExtraCard() {
        val deck = intArrayOf(0, 1, 6, 1, 6, 0)
        val start = MemoryTurn().reveal(deck, 0)
        assertEquals(start, start.reveal(deck, 0))
        val miss = start.reveal(deck, 1)
        assertTrue(miss.busy)
        assertEquals(miss, miss.reveal(deck, 3))
        assertEquals(MemoryTurn(), miss.conceal())
        val match = start.reveal(deck, 5)
        assertEquals(1, match.pairs)
        assertEquals(match, match.reveal(deck, 0))
        assertFalse(match.solved)
    }

    @Test
    fun onlyTheFinalPairSparklesAndItFitsTheSavedState() {
        val deck = intArrayOf(0, 1, 6, 1, 6, 0)
        val turn = MemoryTurn().reveal(deck, 1).reveal(deck, 3).reveal(deck, 2).reveal(deck, 4)
        val first = turn.reveal(deck, 0)
        val solved = first.reveal(deck, 5)
        assertTrue(solved.solved)
        // The board stores the pair as one Int, the kind of value Android keeps across a rotation.
        val saved: Int = pairMask(first.first, 5)
        assertEquals(listOf(0, 5), deck.indices.filter { celebrates(saved, it) })
        // With no pair recorded, every card joins in rather than none.
        assertEquals(deck.indices.toList(), deck.indices.filter { celebrates(0, it) })
    }
}
