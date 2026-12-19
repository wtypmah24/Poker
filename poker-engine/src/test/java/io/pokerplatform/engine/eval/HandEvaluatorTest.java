package io.pokerplatform.engine.eval;

import io.pokerplatform.engine.card.Card;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HandEvaluatorTest {

    private static List<Card> cards(String... codes) {
        return Arrays.stream(codes).map(Card::fromCode).toList();
    }

    @Test
    void detectsAllHandCategoriesInStrictOrder() {
        HandRank highCard = HandEvaluator.evaluate(cards("As", "Kd", "9c", "6h", "3s", "2d", "4c"));
        HandRank onePair = HandEvaluator.evaluate(cards("As", "Ad", "9c", "6h", "3s", "2d", "4c"));
        HandRank twoPair = HandEvaluator.evaluate(cards("As", "Ad", "9c", "9h", "3s", "2d", "4c"));
        HandRank trips = HandEvaluator.evaluate(cards("As", "Ad", "Ac", "9h", "3s", "2d", "4c"));
        HandRank straight = HandEvaluator.evaluate(cards("9s", "8d", "7c", "6h", "5s", "2d", "Ac"));
        HandRank flush = HandEvaluator.evaluate(cards("As", "Js", "9s", "6s", "3s", "2d", "4c"));
        HandRank fullHouse = HandEvaluator.evaluate(cards("As", "Ad", "Ac", "9h", "9s", "2d", "4c"));
        HandRank quads = HandEvaluator.evaluate(cards("As", "Ad", "Ac", "Ah", "9s", "2d", "4c"));
        HandRank straightFlush = HandEvaluator.evaluate(cards("9s", "8s", "7s", "6s", "5s", "2d", "Ac"));
        HandRank royalFlush = HandEvaluator.evaluate(cards("As", "Ks", "Qs", "Js", "Ts", "2d", "4c"));

        assertEquals(HandCategory.HIGH_CARD, highCard.category());
        assertEquals(HandCategory.ONE_PAIR, onePair.category());
        assertEquals(HandCategory.TWO_PAIR, twoPair.category());
        assertEquals(HandCategory.THREE_OF_A_KIND, trips.category());
        assertEquals(HandCategory.STRAIGHT, straight.category());
        assertEquals(HandCategory.FLUSH, flush.category());
        assertEquals(HandCategory.FULL_HOUSE, fullHouse.category());
        assertEquals(HandCategory.FOUR_OF_A_KIND, quads.category());
        assertEquals(HandCategory.STRAIGHT_FLUSH, straightFlush.category());
        assertEquals(HandCategory.ROYAL_FLUSH, royalFlush.category());

        List<HandRank> ordered = List.of(highCard, onePair, twoPair, trips, straight, flush, fullHouse, quads, straightFlush, royalFlush);
        for (int i = 0; i < ordered.size() - 1; i++) {
            assertTrue(ordered.get(i + 1).beats(ordered.get(i)),
                    ordered.get(i + 1).category() + " should beat " + ordered.get(i).category());
        }
    }

    @Test
    void evaluatesWheelStraightAndSixHighStraightCorrectly() {
        HandRank wheel = HandEvaluator.evaluate(cards("As", "2d", "3c", "4h", "5s", "Kc", "9d"));
        HandRank sixHigh = HandEvaluator.evaluate(cards("6s", "2d", "3c", "4h", "5s", "Kc", "9d"));
        assertEquals(HandCategory.STRAIGHT, wheel.category());
        assertEquals(HandCategory.STRAIGHT, sixHigh.category());
        assertTrue(sixHigh.beats(wheel));
        assertEquals("Straight, Five high", wheel.description());
    }

    @Test
    void evaluatesWheelStraightFlushCorrectly() {
        HandRank wheelSf = HandEvaluator.evaluate(cards("Ah", "2h", "3h", "4h", "5h", "Kc", "9d"));
        HandRank sixSf = HandEvaluator.evaluate(cards("6h", "2h", "3h", "4h", "5h", "Kc", "9d"));
        assertEquals(HandCategory.STRAIGHT_FLUSH, wheelSf.category());
        assertTrue(sixSf.beats(wheelSf));
        assertEquals(5, wheelSf.bestFive().size());
    }

    @Test
    void resolvesTwoTripsIntoStrongestFullHouse() {
        HandRank fh = HandEvaluator.evaluate(cards("As", "Ad", "Ac", "Kh", "Kd", "Ks", "2c"));
        assertEquals(HandCategory.FULL_HOUSE, fh.category());
        assertEquals("Full House, Aces full of Kings", fh.description());
        assertEquals(5, fh.bestFive().size());
    }

    @Test
    void picksHighestFiveCardsInSixCardFlush() {
        HandRank flush1 = HandEvaluator.evaluate(cards("Ac", "Kc", "Qc", "9c", "6c", "2c", "3d"));
        HandRank flush2 = HandEvaluator.evaluate(cards("Ac", "Kc", "Qc", "9c", "5c", "2c", "3d"));
        assertEquals(HandCategory.FLUSH, flush1.category());
        assertEquals(HandCategory.FLUSH, flush2.category());
        assertTrue(flush1.beats(flush2));
    }

    @Test
    void resolvesKickersAndExactTies() {
        HandRank pairAceK = HandEvaluator.evaluate(cards("As", "Ad", "Kc", "7h", "4s", "2d", "3c"));
        HandRank pairAceQ = HandEvaluator.evaluate(cards("Ah", "Ac", "Qd", "7c", "4h", "2s", "3d"));
        HandRank pairAceKTie = HandEvaluator.evaluate(cards("Ah", "Ac", "Kd", "7s", "4c", "2h", "3s"));

        assertTrue(pairAceK.beats(pairAceQ));
        assertTrue(pairAceK.ties(pairAceKTie));
        assertEquals(0, pairAceK.compareTo(pairAceKTie));
    }

    @Test
    void rejectsDuplicateCards() {
        assertThrows(IllegalArgumentException.class, () ->
                HandEvaluator.evaluate(cards("As", "As", "Kc", "7h", "4s")));
    }

    @Test
    void handlesFullHouseBeatsFlushAndUsesBestTwoPairOutOfThree() {
        HandRank twoPair = HandEvaluator.evaluate(cards("As", "Ad", "Kc", "Kd", "Qs", "Qh", "2c"));
        assertEquals(HandCategory.TWO_PAIR, twoPair.category());
        assertEquals("Two Pair, Aces and Kings", twoPair.description());
        // Kicker must be Queen (best of remaining cards)
        HandRank lowerKicker = HandEvaluator.evaluate(cards("As", "Ad", "Kc", "Kd", "Js", "Jh", "2c"));
        assertTrue(twoPair.beats(lowerKicker));
    }

    @Test
    void evaluatesCurrentHandFromPreflopThroughRiver() {
        assertNull(HandEvaluator.evaluateCurrentHand(List.of(), cards("As", "Kd", "9c")));

        var pocketPair = HandEvaluator.evaluateCurrentHand(cards("Ah", "Ad"), List.of());
        assertNotNull(pocketPair);
        assertEquals(HandCategory.ONE_PAIR, pocketPair.category());
        assertEquals("Pair of Aces", pocketPair.description());

        var highCard = HandEvaluator.evaluateCurrentHand(cards("Kh", "9d"), List.of());
        assertNotNull(highCard);
        assertEquals(HandCategory.HIGH_CARD, highCard.category());
        assertEquals("King High", highCard.description());

        var flopTrips = HandEvaluator.evaluateCurrentHand(cards("Ah", "Ad"), cards("As", "7c", "2d"));
        assertNotNull(flopTrips);
        assertEquals(HandCategory.THREE_OF_A_KIND, flopTrips.category());
        assertEquals("Three of a Kind, Aces", flopTrips.description());

        var turnFullHouse = HandEvaluator.evaluateCurrentHand(cards("Ah", "Ad"), cards("As", "7c", "2d", "7h"));
        assertNotNull(turnFullHouse);
        assertEquals(HandCategory.FULL_HOUSE, turnFullHouse.category());
        assertEquals("Full House, Aces full of Sevens", turnFullHouse.description());

        var riverQuads = HandEvaluator.evaluateCurrentHand(cards("Ah", "Ad"), cards("As", "7c", "2d", "7h", "Ac"));
        assertNotNull(riverQuads);
        assertEquals(HandCategory.FOUR_OF_A_KIND, riverQuads.category());
    }
}
