package io.pokerplatform.nn;

import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.PlayerStatus;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.SeatView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Онлайн-трекер HUD-статистики и архетипов оппонентов за столом.
 * Автоматически работает через PlayerView (в живой игре) и уточняется через GameEvent (в Арене/обучении).
 */
public final class OpponentTracker {
    private static final float EMA_ALPHA = 0.05f;

    public record OpponentSummary(
            float avgVpip,
            float avgPfr,
            float avgFlopFold,
            float avgFlopAggro,
            float avgTrFold,
            float avgTrAggro,
            float avgWtsd,
            float confidence
    ) {
        public static final OpponentSummary NEUTRAL =
                new OpponentSummary(
                        0.24f,
                        0.18f,
                        0.40f,
                        0.30f,
                        0.35f,
                        0.28f,
                        0.22f,
                        0.0f
        );
    }

    public record OpponentRead(
            String playerId,
            String archetype,
            int handsObserved,
            double vpipPercent,
            double pfrPercent,
            double flopFoldPercent,
            double flopAggroPercent,
            double trFoldPercent,
            double trAggroPercent,
            double wtsdPercent
    ) {
    }

    private static final class PlayerStats {
        int hands = 0;
        float vpip = 0.24f;
        float pfr = 0.18f;
        float flopFold = 0.40f;
        float flopAggro = 0.30f;
        float trFold = 0.35f;
        float trAggro = 0.28f;
        float wtsd = 0.22f;
    }

    private final Map<String, PlayerStats> statsByPlayer = new HashMap<>();

    private long currentViewHand = -1;
    private long lastEventHand = -1;
    private long currentBigBlind = 20;
    private final Set<String> viewParticipants = new HashSet<>();
    private final Set<String> viewVpip = new HashSet<>();
    private final Set<String> viewPfr = new HashSet<>();
    private final Set<String> viewFlopFold = new HashSet<>();
    private final Set<String> viewFlopActed = new HashSet<>();
    private final Set<String> viewFlopAggro = new HashSet<>();
    private final Set<String> viewTrFold = new HashSet<>();
    private final Set<String> viewTrActed = new HashSet<>();
    private final Set<String> viewTrAggro = new HashSet<>();
    private final Set<String> viewShowdown = new HashSet<>();

    public synchronized void reset() {
        statsByPlayer.clear();
        clearViewHandState();
        currentViewHand = -1;
        lastEventHand = -1;
    }

    public synchronized void observeView(PlayerView view, String selfId) {
        long hn = view.handNumber();
        if (hn <= 0) return;

        if (currentViewHand != -1 && hn != currentViewHand) {
            if (currentViewHand > lastEventHand) {
                flushViewHand();
            }
            clearViewHandState();
        }
        currentViewHand = hn;
        currentBigBlind = Math.max(1L, view.config().bigBlind());

        if (hn <= lastEventHand) {
            return;
        }

        GamePhase phase = view.phase();
        for (SeatView s : view.seats()) {
            String pid = s.playerId();
            if (selfId.equals(pid)) continue;
            if (s.status() != PlayerStatus.SITTING_OUT && s.status() != PlayerStatus.ELIMINATED) {
                viewParticipants.add(pid);
            }

            String act = s.lastAction();
            if (act == null) continue;

            if (phase == GamePhase.PRE_FLOP) {
                if ("CALL".equals(act) || "BET".equals(act) || "RAISE".equals(act) || "ALL_IN".equals(act)) {
                    viewVpip.add(pid);
                }
                if (("BET".equals(act) || "RAISE".equals(act) || "ALL_IN".equals(act))
                        && s.totalContribution() > currentBigBlind) {
                    viewPfr.add(pid);
                }
            } else if (phase == GamePhase.FLOP) {
                if (!"SB".equals(act) && !"BB".equals(act)) {
                    viewFlopActed.add(pid);
                    if ("FOLD".equals(act)) viewFlopFold.add(pid);
                    if ("BET".equals(act) || "RAISE".equals(act) || "ALL_IN".equals(act)) viewFlopAggro.add(pid);
                }
            } else if (phase == GamePhase.TURN || phase == GamePhase.RIVER) {
                if (!"SB".equals(act) && !"BB".equals(act)) {
                    viewTrActed.add(pid);
                    if ("FOLD".equals(act)) viewTrFold.add(pid);
                    if ("BET".equals(act) || "RAISE".equals(act) || "ALL_IN".equals(act)) viewTrAggro.add(pid);
                }
            } else if (phase == GamePhase.SHOWDOWN || phase == GamePhase.HAND_COMPLETE) {
                if (s.status().isInHand()) {
                    viewShowdown.add(pid);
                }
            }
        }
    }

    public synchronized void observeHandEvents(long bigBlind, List<GameEvent> events) {
        if (events == null || events.isEmpty()) return;

        Set<String> participants = new HashSet<>();
        Set<String> vpip = new HashSet<>();
        Set<String> pfr = new HashSet<>();
        Set<String> flopActed = new HashSet<>();
        Set<String> flopFold = new HashSet<>();
        Set<String> flopAggro = new HashSet<>();
        Set<String> trActed = new HashSet<>();
        Set<String> trFold = new HashSet<>();
        Set<String> trAggro = new HashSet<>();
        Set<String> showdown = new HashSet<>();

        long handNum = -1;
        long highestPre = Math.max(1L, bigBlind);

        for (GameEvent ev : events) {
            if (ev instanceof GameEvent.HandStarted hs) {
                handNum = hs.handNumber();
                participants.addAll(hs.participantIds());
            } else if (ev instanceof GameEvent.PlayerActed pa) {
                String pid = pa.playerId();
                ActionType act = pa.action();
                boolean isAggro = act == ActionType.BET || act == ActionType.RAISE
                        || (act == ActionType.ALL_IN && pa.addedAmount() > 0);

                if (pa.phase() == GamePhase.PRE_FLOP) {
                    if (act == ActionType.CALL || act == ActionType.BET
                            || act == ActionType.RAISE || act == ActionType.ALL_IN) {
                        vpip.add(pid);
                    }
                    if (act == ActionType.RAISE || act == ActionType.BET
                            || (act == ActionType.ALL_IN && pa.totalStreetBet() > highestPre)) {
                        pfr.add(pid);
                        highestPre = Math.max(highestPre, pa.totalStreetBet());
                    }
                } else if (pa.phase() == GamePhase.FLOP) {
                    flopActed.add(pid);
                    if (act == ActionType.FOLD) flopFold.add(pid);
                    if (isAggro) flopAggro.add(pid);
                } else if (pa.phase() == GamePhase.TURN || pa.phase() == GamePhase.RIVER) {
                    trActed.add(pid);
                    if (act == ActionType.FOLD) trFold.add(pid);
                    if (isAggro) trAggro.add(pid);
                }
            } else if (ev instanceof GameEvent.ShowdownRevealed sr) {
                showdown.add(sr.playerId());
            }
        }

        if (handNum <= 0 || participants.isEmpty()) return;
        lastEventHand = handNum;
        clearViewHandState();

        commitHand(participants, vpip, pfr, flopActed, flopFold, flopAggro, trActed, trFold, trAggro, showdown);
    }

    public synchronized OpponentSummary snapshotFor(PlayerView view, String selfId) {
        if (view.seats().isEmpty()) {
            return OpponentSummary.NEUTRAL;
        }

        float sumVpip = 0f, sumPfr = 0f, sumFF = 0f, sumFA = 0f, sumTF = 0f, sumTA = 0f, sumWtsd = 0f;
        float sumHands = 0f;
        int count = 0;

        for (SeatView s : view.seats()) {
            if (selfId.equals(s.playerId())) continue;
            if (s.status() == PlayerStatus.ACTIVE || s.status() == PlayerStatus.ALL_IN) {
                PlayerStats ps = statsByPlayer.get(s.playerId());
                if (ps != null) {
                    sumVpip += ps.vpip; sumPfr += ps.pfr;
                    sumFF += ps.flopFold; sumFA += ps.flopAggro;
                    sumTF += ps.trFold; sumTA += ps.trAggro;
                    sumWtsd += ps.wtsd; sumHands += ps.hands;
                    count++;
                }
            }
        }

        if (count == 0) {
            for (SeatView s : view.seats()) {
                if (selfId.equals(s.playerId())) continue;
                PlayerStats ps = statsByPlayer.get(s.playerId());
                if (ps != null) {
                    sumVpip += ps.vpip; sumPfr += ps.pfr;
                    sumFF += ps.flopFold; sumFA += ps.flopAggro;
                    sumTF += ps.trFold; sumTA += ps.trAggro;
                    sumWtsd += ps.wtsd; sumHands += ps.hands;
                    count++;
                }
            }
        }

        if (count == 0) {
            return OpponentSummary.NEUTRAL;
        }

        float inv = 1.0f / count;
        float conf = Math.min(1.0f, (sumHands * inv) / 30.0f);
        return new OpponentSummary(
                sumVpip * inv, sumPfr * inv,
                sumFF * inv, sumFA * inv,
                sumTF * inv, sumTA * inv,
                sumWtsd * inv, conf
        );
    }

    public synchronized List<OpponentRead> getTrackedReads(String selfId) {
        List<OpponentRead> list = new ArrayList<>();
        for (var e : statsByPlayer.entrySet()) {
            if (selfId.equals(e.getKey())) continue;
            PlayerStats ps = e.getValue();
            if (ps.hands <= 0) continue;
            list.add(new OpponentRead(
                    e.getKey(),
                    classifyArchetype(ps),
                    ps.hands,
                    round1(ps.vpip * 100.0),
                    round1(ps.pfr * 100.0),
                    round1(ps.flopFold * 100.0),
                    round1(ps.flopAggro * 100.0),
                    round1(ps.trFold * 100.0),
                    round1(ps.trAggro * 100.0),
                    round1(ps.wtsd * 100.0)
            ));
        }
        return list;
    }

    private static String classifyArchetype(PlayerStats ps) {
        if (ps.hands < 10) return "Observing (<10h)";
        if (ps.vpip >= 0.45f && ps.pfr <= 0.08f && ps.flopFold >= 0.52f) return "Limp-Trapper";
        if (ps.vpip >= 0.44f && ps.pfr >= 0.25f && ps.trAggro >= 0.42f) return "Maniac";
        if (ps.vpip >= 0.40f && ps.flopFold <= 0.35f && ps.trFold <= 0.35f) return "Calling Station";
        if (ps.vpip <= 0.14f) return "Nit";
        if (ps.vpip <= 0.28f && ps.pfr >= 0.12f) return "GTO / TAG";
        return "LAG / Loose";
    }

    private void flushViewHand() {
        if (viewParticipants.isEmpty()) return;
        commitHand(
                viewParticipants, viewVpip, viewPfr,
                viewFlopActed, viewFlopFold, viewFlopAggro,
                viewTrActed, viewTrFold, viewTrAggro,
                viewShowdown
        );
    }

    private void clearViewHandState() {
        viewParticipants.clear();
        viewVpip.clear();
        viewPfr.clear();
        viewFlopFold.clear();
        viewFlopActed.clear();
        viewFlopAggro.clear();
        viewTrFold.clear();
        viewTrActed.clear();
        viewTrAggro.clear();
        viewShowdown.clear();
    }

    private void commitHand(
            Set<String> participants,
            Set<String> vpip,
            Set<String> pfr,
            Set<String> flopActed,
            Set<String> flopFold,
            Set<String> flopAggro,
            Set<String> trActed,
            Set<String> trFold,
            Set<String> trAggro,
            Set<String> showdown
    ) {
        for (String pid : participants) {
            PlayerStats ps = statsByPlayer.computeIfAbsent(pid, k -> new PlayerStats());
            ps.hands++;
            float alpha = ps.hands < 15 ? (1.0f / (ps.hands + 4.0f)) : EMA_ALPHA;

            ps.vpip = ema(ps.vpip, vpip.contains(pid) ? 1f : 0f, alpha);
            ps.pfr = ema(ps.pfr, pfr.contains(pid) ? 1f : 0f, alpha);
            ps.wtsd = ema(ps.wtsd, showdown.contains(pid) ? 1f : 0f, alpha);

            if (flopActed.contains(pid)) {
                ps.flopFold = ema(ps.flopFold, flopFold.contains(pid) ? 1f : 0f, alpha * 1.4f);
                ps.flopAggro = ema(ps.flopAggro, flopAggro.contains(pid) ? 1f : 0f, alpha * 1.4f);
            }
            if (trActed.contains(pid)) {
                ps.trFold = ema(ps.trFold, trFold.contains(pid) ? 1f : 0f, alpha * 1.5f);
                ps.trAggro = ema(ps.trAggro, trAggro.contains(pid) ? 1f : 0f, alpha * 1.5f);
            }
        }
    }

    private static float ema(float prev, float sample, float alpha) {
        return prev * (1.0f - alpha) + sample * alpha;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}