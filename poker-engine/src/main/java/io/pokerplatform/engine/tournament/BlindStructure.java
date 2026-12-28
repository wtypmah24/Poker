package io.pokerplatform.engine.tournament;

import java.util.List;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
/**
 * Ordered blind schedule for tournaments with reusable presets.
 */
public record BlindStructure(String name, List<BlindLevel> levels) {
    public BlindStructure {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (levels == null || levels.isEmpty()) {
            throw new IllegalArgumentException("levels must not be empty");
        }
        levels = Collections.unmodifiableList(new ArrayList<>(levels));
    }

    public BlindLevel levelAt(int zeroBasedIndex) {
        int clamped = Math.max(0, Math.min(zeroBasedIndex, levels.size() - 1));
        return levels.get(clamped);
    }

    public static BlindStructure standard(int durationSeconds) {
        return new BlindStructure("Standard", Collections.unmodifiableList(Arrays.asList(
                new BlindLevel(1, 10, 20, 0, durationSeconds),
                new BlindLevel(2, 15, 30, 0, durationSeconds),
                new BlindLevel(3, 25, 50, 0, durationSeconds),
                new BlindLevel(4, 50, 100, 10, durationSeconds),
                new BlindLevel(5, 75, 150, 15, durationSeconds),
                new BlindLevel(6, 100, 200, 25, durationSeconds),
                new BlindLevel(7, 150, 300, 30, durationSeconds),
                new BlindLevel(8, 200, 400, 50, durationSeconds),
                new BlindLevel(9, 300, 600, 75, durationSeconds),
                new BlindLevel(10, 500, 1000, 100, durationSeconds),
                new BlindLevel(11, 800, 1600, 200, durationSeconds),
                new BlindLevel(12, 1200, 2400, 300, durationSeconds)
        )));
    }

    public static BlindStructure turbo() {
        return standard(60);
    }

    public static BlindStructure hyperTurbo() {
        return standard(30);
    }

    public static BlindStructure regular() {
        return standard(180);
    }

    public static BlindStructure fromSpeed(String speed) {
        if (speed == null) {
            return turbo();
        }
        return switch (speed.toUpperCase()) {
            case "HYPER", "HYPER_TURBO" -> hyperTurbo();
            case "REGULAR", "STANDARD" -> regular();
            default -> turbo();
        };
    }
}
