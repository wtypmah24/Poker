package io.pokerplatform.engine.card;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Standard 52-card deck supporting deterministic Fisher-Yates shuffling.
 * Reusable across hands via {@link #resetAndShuffle(Random)} to minimize allocations in simulations.
 */
public final class Deck {
    private final Card[] cards = new Card[Card.DECK_SIZE];
    private int cursor = 0;

    public Deck() {
        reset();
    }

    public void reset() {
        for (int i = 0; i < Card.DECK_SIZE; i++) {
            cards[i] = Card.fromId(i);
        }
        cursor = 0;
    }

    public void shuffle(Random random) {
        for (int i = Card.DECK_SIZE - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            Card tmp = cards[i];
            cards[i] = cards[j];
            cards[j] = tmp;
        }
        cursor = 0;
    }

    public void resetAndShuffle(Random random) {
        reset();
        shuffle(random);
    }

    public Card deal() {
        if (cursor >= Card.DECK_SIZE) {
            throw new IllegalStateException("Deck is exhausted");
        }
        return cards[cursor++];
    }

    public List<Card> deal(int count) {
        if (count < 0 || cursor + count > Card.DECK_SIZE) {
            throw new IllegalStateException("Cannot deal " + count + " cards; remaining=" + remaining());
        }
        List<Card> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            result.add(cards[cursor++]);
        }
        return result;
    }

    public void burn() {
        deal();
    }

    public int remaining() {
        return Card.DECK_SIZE - cursor;
    }
}
