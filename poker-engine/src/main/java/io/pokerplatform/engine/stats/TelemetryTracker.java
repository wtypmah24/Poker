package io.pokerplatform.engine.stats;

import io.pokerplatform.engine.event.GameEvent;
import java.util.stream.Collectors;
import java.util.Collections;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GamePhase;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java telemetry tracker deriving preflop, showdown, and postflop street-by-street HUD
 * metrics from {@link GameEvent} streams emitted by {@code TableEngine}.
 * <p>
 * Reused across both headless bot simulations and live multiplayer tables so statistics
 * calculations remain in a single authoritative place.
 */
public final class TelemetryTracker {
    public record CategoryStat(String category, int count, double percent) {
    }

    public record BigPotEntry(int handNumber, String winnerName, long potAmount, String handDescription) {
    }

    private static final class PlayerCounter {
        String displayName;
        int handsPlayed = 0;
        int handsWon = 0;
        long netChips = 0L;
        double netBb = 0.0;
        int vpipHands = 0;
        int pfrHands = 0;
        int threeBetOpps = 0;
        int threeBetMade = 0;
        int aggressiveActions = 0;
        int callActions = 0;
        int allIns = 0;
        int showdownsReached = 0;
        int showdownsWon = 0;

        int flopsSeen = 0;
        int wonWhenSawFlop = 0;
        int cbetFlopOpps = 0;
        int cbetFlopMade = 0;
        int facedCbetFlop = 0;
        int foldedCbetFlop = 0;

        int flopActionsTotal = 0;
        int flopActionsAggro = 0;
        int turnActionsTotal = 0;
        int turnActionsAggro = 0;
        int riverActionsTotal = 0;
        int riverActionsAggro = 0;

        int facedRiverBet = 0;
        int foldedRiverBet = 0;

        long biggestPot = 0L;
        int bestScore = -1;
        String bestDesc = "—";

        PlayerCounter(String displayName) {
            this.displayName = displayName;
        }
    }

    private final Map<String, PlayerCounter> counters = new LinkedHashMap<>();
    private final Map<String, Integer> winningCategories = new LinkedHashMap<>();
    private final List<BigPotEntry> topPots = new ArrayList<>();
    private int totalShowdowns = 0;

    public void registerPlayer(String playerId, String displayName) {
        if (playerId == null || playerId.trim().isEmpty()) {
            return;
        }
        String safeName = (displayName == null || displayName.trim().isEmpty()) ? playerId : displayName;
        PlayerCounter counter = counters.get(playerId);
        if (counter == null) {
            counters.put(playerId, new PlayerCounter(safeName));
        } else {
            counter.displayName = safeName;
        }
    }

    public int totalShowdowns() {
        return totalShowdowns;
    }

    public int handsPlayed(String playerId) {
        PlayerCounter c = counters.get(playerId);
        return c == null ? 0 : c.handsPlayed;
    }

    public int handsWon(String playerId) {
        PlayerCounter c = counters.get(playerId);
        return c == null ? 0 : c.handsWon;
    }

    public void recordWinners(Collection<String> winnerIds) {
        if (winnerIds == null) {
            return;
        }
        for (String winnerId : winnerIds) {
            counterFor(winnerId).handsWon++;
        }
    }

    public void consumeHandEvents(int globalHandNum, long bigBlind, List<GameEvent> events, List<String> winners) {
        if (events == null || events.isEmpty()) {
            return;
        }
        long safeBb = Math.max(1L, bigBlind);
        Set<String> participants = new HashSet<>();
        Set<String> foldedPreflop = new HashSet<>();
        Set<String> vpipThisHand = new HashSet<>();
        Set<String> pfrThisHand = new HashSet<>();
        Set<String> threeBetOppThisHand = new HashSet<>();
        Set<String> threeBetMadeThisHand = new HashSet<>();

        Set<String> facedFlopCBetThisHand = new HashSet<>();
        Set<String> foldedFlopCBetThisHand = new HashSet<>();
        Set<String> facedRiverBetThisHand = new HashSet<>();
        Set<String> foldedRiverBetThisHand = new HashSet<>();

        Map<String, String> showdownCats = new HashMap<>();
        Map<String, Long> handNetByPlayer = new HashMap<>();

        long highestPreflopBet = safeBb;
        int preflopRaiseCount = 0;
        String preflopAggressor = null;

        boolean sawFlop = false;
        boolean flopBetOccurred = false;
        boolean cbetOppRecorded = false;
        boolean flopCBetActive = false;
        boolean flopRaisedAfterCBet = false;
        boolean riverBetActive = false;
        boolean reachedShowdown = false;

        for (GameEvent ev : events) {
            if (ev instanceof GameEvent.PlayerSeated ps) {
                registerPlayer(ps.playerId(), ps.displayName());
            } else if (ev instanceof GameEvent.HandStarted hs) {
                safeBb = Math.max(1L, hs.bigBlind());
                highestPreflopBet = Math.max(highestPreflopBet, safeBb);
                for (String pid : hs.participantIds()) {
                    participants.add(pid);
                    counterFor(pid).handsPlayed++;
                }
            } else if (ev instanceof GameEvent.BlindPosted bp) {
                handNetByPlayer.merge(bp.playerId(), -bp.amount(), Long::sum);
            } else if (ev instanceof GameEvent.StreetDealt sd) {
                if (sd.phase() == GamePhase.FLOP) {
                    sawFlop = true;
                }
            } else if (ev instanceof GameEvent.PlayerActed pa) {
                String pid = pa.playerId();
                PlayerCounter counter = counterFor(pid);
                ActionType act = pa.action();
                handNetByPlayer.merge(pid, -pa.addedAmount(), Long::sum);

                boolean isBetOrRaise = act == ActionType.BET || act == ActionType.RAISE
                        || (act == ActionType.ALL_IN && pa.addedAmount() > 0);

                if (pa.phase() == GamePhase.PRE_FLOP) {
                    if (act == ActionType.FOLD) {
                        foldedPreflop.add(pid);
                    }
                    if (act == ActionType.CALL || act == ActionType.BET
                            || act == ActionType.RAISE || act == ActionType.ALL_IN) {
                        vpipThisHand.add(pid);
                    }
                    if (preflopRaiseCount == 1) {
                        threeBetOppThisHand.add(pid);
                    }
                    boolean isPreflopRaise = act == ActionType.RAISE || act == ActionType.BET
                            || (act == ActionType.ALL_IN && pa.totalStreetBet() > highestPreflopBet);
                    if (isPreflopRaise) {
                        pfrThisHand.add(pid);
                        if (preflopRaiseCount == 1) {
                            threeBetMadeThisHand.add(pid);
                        }
                        preflopRaiseCount++;
                        preflopAggressor = pid;
                        highestPreflopBet = Math.max(highestPreflopBet, pa.totalStreetBet());
                    }
                } else if (pa.phase() == GamePhase.FLOP) {
                    counter.flopActionsTotal++;
                    if (isBetOrRaise) {
                        counter.flopActionsAggro++;
                    }

                    if (!flopBetOccurred && preflopAggressor != null && pid.equals(preflopAggressor) && !cbetOppRecorded) {
                        cbetOppRecorded = true;
                        counter.cbetFlopOpps++;
                        if (isBetOrRaise) {
                            counter.cbetFlopMade++;
                            flopCBetActive = true;
                        }
                    } else if (flopCBetActive && !flopRaisedAfterCBet && !pid.equals(preflopAggressor)) {
                        facedFlopCBetThisHand.add(pid);
                        if (act == ActionType.FOLD) {
                            foldedFlopCBetThisHand.add(pid);
                        }
                        if (act == ActionType.RAISE || (act == ActionType.ALL_IN && pa.addedAmount() > 0)) {
                            flopRaisedAfterCBet = true;
                        }
                    }

                    if (isBetOrRaise) {
                        flopBetOccurred = true;
                    }
                } else if (pa.phase() == GamePhase.TURN) {
                    counter.turnActionsTotal++;
                    if (isBetOrRaise) {
                        counter.turnActionsAggro++;
                    }
                } else if (pa.phase() == GamePhase.RIVER) {
                    counter.riverActionsTotal++;
                    if (isBetOrRaise) {
                        counter.riverActionsAggro++;
                    }

                    if (riverBetActive) {
                        if (act == ActionType.FOLD || act == ActionType.CALL
                                || act == ActionType.RAISE || act == ActionType.ALL_IN) {
                            facedRiverBetThisHand.add(pid);
                            if (act == ActionType.FOLD) {
                                foldedRiverBetThisHand.add(pid);
                            }
                        }
                    }
                    if (isBetOrRaise) {
                        riverBetActive = true;
                    }
                }

                if (act == ActionType.BET || act == ActionType.RAISE || act == ActionType.ALL_IN) {
                    counter.aggressiveActions++;
                } else if (act == ActionType.CALL) {
                    counter.callActions++;
                }
                if (pa.isAllIn()) {
                    counter.allIns++;
                }
            } else if (ev instanceof GameEvent.UncalledBetReturned ub) {
                handNetByPlayer.merge(ub.playerId(), ub.amount(), Long::sum);
            } else if (ev instanceof GameEvent.ShowdownRevealed sr) {
                reachedShowdown = true;
                PlayerCounter counter = counterFor(sr.playerId());
                counter.showdownsReached++;
                showdownCats.put(sr.playerId(), sr.category().displayName());
                if (sr.score() > counter.bestScore) {
                    counter.bestScore = sr.score();
                    counter.bestDesc = sr.description();
                }
            } else if (ev instanceof GameEvent.PotAwarded pa) {
                handNetByPlayer.merge(pa.playerId(), pa.awardedAmount(), Long::sum);
                PlayerCounter counter = counterFor(pa.playerId());
                counter.biggestPot = Math.max(counter.biggestPot, pa.awardedAmount());

                String catLabel = showdownCats.containsKey(pa.playerId())
                        ? showdownCats.get(pa.playerId())
                        : "No Showdown (Fold)";
                winningCategories.merge(catLabel, 1, Integer::sum);

                recordBigPot(globalHandNum, counter.displayName, pa.awardedAmount(), pa.winningHandDescription());
            }
        }

        for (String pid : vpipThisHand) counterFor(pid).vpipHands++;
        for (String pid : pfrThisHand) counterFor(pid).pfrHands++;
        for (String pid : threeBetOppThisHand) counterFor(pid).threeBetOpps++;
        for (String pid : threeBetMadeThisHand) counterFor(pid).threeBetMade++;
        for (String pid : facedFlopCBetThisHand) counterFor(pid).facedCbetFlop++;
        for (String pid : foldedFlopCBetThisHand) counterFor(pid).foldedCbetFlop++;
        for (String pid : facedRiverBetThisHand) counterFor(pid).facedRiverBet++;
        for (String pid : foldedRiverBetThisHand) counterFor(pid).foldedRiverBet++;

        for (var entry : handNetByPlayer.entrySet()) {
            PlayerCounter counter = counterFor(entry.getKey());
            counter.netChips += entry.getValue();
            counter.netBb += (double) entry.getValue() / safeBb;
        }

        if (sawFlop) {
            for (String pid : participants) {
                if (!foldedPreflop.contains(pid)) {
                    PlayerCounter counter = counterFor(pid);
                    counter.flopsSeen++;
                    if (winners != null && winners.contains(pid)) {
                        counter.wonWhenSawFlop++;
                    }
                }
            }
        }

        if (reachedShowdown) {
            totalShowdowns++;
            if (winners != null) {
                for (String w : winners) {
                    if (showdownCats.containsKey(w)) {
                        counterFor(w).showdownsWon++;
                    }
                }
            }
        }
    }

    public HudStats statsFor(String playerId, String fallbackDisplayName) {
        PlayerCounter c = counters.get(playerId);
        if (c == null) {
            return HudStats.empty(playerId, fallbackDisplayName != null ? fallbackDisplayName : playerId);
        }
        String name = (fallbackDisplayName != null && !fallbackDisplayName.trim().isEmpty())
                ? fallbackDisplayName
                : c.displayName;
        int hp = c.handsPlayed;
        int hw = c.handsWon;
        double bb100 = hp == 0 ? 0.0 : round2((c.netBb * 100.0) / hp);
        double af = c.callActions == 0 ? c.aggressiveActions : round2((double) c.aggressiveActions / c.callActions);

        return new HudStats(
                playerId,
                name,
                hp,
                hw,
                pct(hw, hp),
                c.netChips,
                round2(c.netBb),
                bb100,
                pct(c.vpipHands, hp),
                pct(c.pfrHands, hp),
                pct(c.threeBetMade, c.threeBetOpps),
                af,
                pct(c.showdownsReached, hp),
                pct(c.showdownsWon, c.showdownsReached),
                pct(c.wonWhenSawFlop, c.flopsSeen),
                pct(c.cbetFlopMade, c.cbetFlopOpps),
                pct(c.foldedCbetFlop, c.facedCbetFlop),
                pct(c.flopActionsAggro, c.flopActionsTotal),
                pct(c.turnActionsAggro, c.turnActionsTotal),
                pct(c.riverActionsAggro, c.riverActionsTotal),
                pct(c.foldedRiverBet, c.facedRiverBet),
                c.allIns,
                c.biggestPot,
                c.bestDesc
        );
    }

    public List<HudStats> snapshotAll() {
        List<HudStats> list = new ArrayList<>(counters.size());
        for (var entry : counters.entrySet()) {
            list.add(statsFor(entry.getKey(), entry.getValue().displayName));
        }
        return list;
    }

    public List<CategoryStat> buildCategoryStats() {
        int total = winningCategories.values().stream().mapToInt(Integer::intValue).sum();
        if (total == 0) {
            return Collections.emptyList();
        }
        return winningCategories.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .map(e -> new CategoryStat(e.getKey(), e.getValue(), round2((e.getValue() * 100.0) / total)))
                .collect(Collectors.toList());
    }

    public List<BigPotEntry> buildTopPots() {
        return Collections.unmodifiableList(new ArrayList<>(topPots));
    }

    public static double pct(int num, int den) {
        return den == 0 ? 0.0 : round2((num * 100.0) / den);
    }

    public static double round2(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return 0.0;
        }
        return Math.round(v * 100.0) / 100.0;
    }

    private PlayerCounter counterFor(String playerId) {
        return counters.computeIfAbsent(playerId, PlayerCounter::new);
    }

    private void recordBigPot(int handNumber, String winnerName, long amount, String desc) {
        if (topPots.size() >= 8 && amount <= topPots.get(topPots.size() - 1).potAmount()) {
            return;
        }
        topPots.add(new BigPotEntry(handNumber, winnerName, amount, desc));
        topPots.sort(Comparator.comparingLong(BigPotEntry::potAmount).reversed());
        if (topPots.size() > 8) {
            topPots.remove(topPots.size() - 1);
        }
    }
}
