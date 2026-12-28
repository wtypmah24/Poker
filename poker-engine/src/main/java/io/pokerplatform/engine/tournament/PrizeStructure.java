package io.pokerplatform.engine.tournament;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Standard tournament payout calculator using virtual chips only.
 */
public final class PrizeStructure {
    private PrizeStructure() {
    }

    public static List<Payout> calculate(int playerCount, long totalPrizePool) {
        if (playerCount <= 0 || totalPrizePool < 0) {
            return Collections.emptyList();
        }

        double[] percentages;
        if (playerCount <= 3) {
            percentages = new double[]{1.0};
        } else if (playerCount <= 5) {
            percentages = new double[]{0.65, 0.35};
        } else if (playerCount <= 10) {
            percentages = new double[]{0.50, 0.30, 0.20};
        } else if (playerCount <= 18) {
            percentages = new double[]{0.40, 0.25, 0.15, 0.10, 0.06, 0.04};
        } else {
            percentages = new double[]{0.35, 0.22, 0.14, 0.10, 0.07, 0.05, 0.04, 0.03};
        }

        List<Payout> payouts = new ArrayList<>(percentages.length);
        long distributed = 0;
        for (int i = 0; i < percentages.length; i++) {
            long amount;
            if (i == percentages.length - 1) {
                amount = totalPrizePool - distributed;
            } else {
                amount = Math.round(totalPrizePool * percentages[i]);
                distributed += amount;
            }
            payouts.add(new Payout(i + 1, percentages[i] * 100.0, amount));
        }
        return payouts;
    }
}
