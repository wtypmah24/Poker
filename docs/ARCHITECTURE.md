# Architecture & Design Decisions

## 1. Module Dependency Graph

Dependencies flow strictly in one direction with zero circular dependencies:

```text
poker-engine   (pure Java 21, ZERO runtime dependencies)
     ▲
     │
poker-bots     (Bot API, built-in bots, headless ArenaRunner)
     ▲
     │
poker-backend  (Spring Boot 3.4.3, WebSocket /poker/ws, repositories, schedulers)
     │
     ▼ (runtime static assets from META-INF/resources)
poker-frontend (React + TypeScript + Vite)
```

Notice that `spring-boot-dependencies` BOM is imported **only** inside `poker-backend/pom.xml`, not in the root `pom.xml`. This guarantees `poker-engine` and `poker-bots` stay permanently free of Spring, Jackson, Servlet, or WebSocket classes.

## 2. Core Engine Guarantees (`poker-engine`)

### Authoritative State Machine (`TableEngine`)
- Phases: `WAITING → PRE_FLOP → FLOP → TURN → RIVER → SHOWDOWN → HAND_COMPLETE`.
- Engine makes no distinction between human players and bots; both submit `PlayerAction` records and receive `PlayerView` records.
- Every action is validated against server-computed `LegalActions`.

### Subtle No-Limit Texas Hold'em Rules Implemented
- **Heads-Up Positioning**: With 2 active players, the dealer button is the Small Blind and acts **first** pre-flop and **second** post-flop.
- **Short Blind All-Ins**: If SB or BB cannot cover the full blind, they go all-in for their remaining stack while `currentBet` pre-flop remains at least the full `bigBlind`.
- **Incomplete Short All-In Raise**: A short all-in raising less than `lastFullRaiseSize` updates `currentBet` without clearing `actedSinceLastFullRaise`, so players who already acted can only call or fold (cannot re-raise).
- **Side Pots & Dead Money**: `PotCalculator` builds ordered main/side pots from total hand contributions across all players, preserving folded players' dead money.
- **Uncalled Bet Return**: Excess chips above the second-highest contributor are returned immediately when a betting round closes or everyone folds.
- **Split Pots & Odd Chips**: Tied winners split evenly; any remainder chips are awarded one-by-one clockwise starting strictly after the dealer button.
- **Automatic All-In Runout**: When fewer than 2 non-all-in active players remain and bets are matched, remaining community cards are dealt automatically straight to showdown.

### Fast Bitmask Hand Evaluator (`HandEvaluator`)
- Evaluates 5–7 cards using 13-bit rank masks per suit and overall rank counts — avoiding combination enumeration.
- Rejects duplicate cards via a 64-bit `seenCardsMask`.
- Packs `(category, r1, r2, r3, r4, r5)` into a single positive 32-bit `int` where higher is always strictly stronger.
- Handles wheel straights (`A-2-3-4-5`) and wheel straight flushes accurately.

### Determinism, Events, and Replay
- `TableEngine.startHand(long seed)` initializes a deterministic Fisher-Yates shuffle.
- Events (`GameEvent` sealed interface) contain no wall-clock timestamps so two runs with identical seeds and actions yield identical event streams.
- `HandReplay.replay(replay)` reconstructs the hand from scratch on a fresh `TableEngine` instance.

### Hidden Information Isolation
- `TableEngine.getPlayerView(String viewerPlayerId)` is the **sole** view exposed to both human WebSocket clients and AI bots.
- Unrevealed opponent hole cards are stripped to an empty list inside the engine itself — impossible to leak via serialization bugs.

## 3. AI Arena Foundation (`poker-bots`)
- `PokerBot` defines `decide(PlayerView view) -> PlayerAction`.
- Built-in implementations:
  - `RandomBot`: seeded uniform baseline over legal actions.
  - `RuleBasedBot`: configurable `TAG`, `LAG`, and `BALANCED` profiles using Chen-inspired preflop scores, `HandEvaluator` postflop evaluation, draw detection, and pot odds.
- `ArenaRunner` executes automated multi-hand simulations headless against `TableEngine` (achieving thousands of hands/sec on a single thread).
- Future extensions (MCTS, CFR, neural bots, parallel multi-match benchmarks, Elo rankings) can live in new modules depending only on `poker-engine` and `poker-bots`.

## 4. Backend Architecture (`poker-backend`)
- **Single-Origin WebSocket**: Plain JSON envelopes over `/poker/ws` (avoids STOMP/SockJS complexity while supporting easy debugging and reconnection).
- **Per-Table Locking**: Each `TableRoom` synchronizes mutations on its own private lock, allowing concurrent tables to run independently without deadlocks.
- **Persistence Boundaries**: `GameTableRepository`, `TournamentRepository`, and `HandHistoryStore` isolate storage so Postgres/Redis can be added later without modifying `poker-engine` or core game flow.
- **Multi-Table Tournaments (MTT)**: `TournamentRoom` coordinates multiple `TableRoom` instances, runs blind level timers using `BlindStructure`, computes placements/payouts via `PrizeStructure`, and delegates table balancing & table breaking (down to final table) to the pure-Java `TableBalancer` in `poker-engine`.
- **Reconnection & Disconnections**: Clients persist `{ playerId, sessionToken, displayName }` in `localStorage`. On reconnect, the server restores identity and pushes the latest private `TABLE_STATE`. If a disconnected player's turn expires after a 15s grace period, the server auto-checks (if free) or auto-folds.

## 5. Build & Containerization
- `poker-frontend` uses `frontend-maven-plugin` to download Node `v22.14.0`, install npm packages, compile TypeScript + Vite into `dist/`, and copy static files into `META-INF/resources/`.
- `poker-backend` packages `poker-frontend` as a runtime JAR dependency, so Spring Boot serves the SPA directly from port `8080`.
- `Dockerfile` uses a multi-stage build (`maven:3.9.9-eclipse-temurin-21` → `eclipse-temurin:21-jre-alpine`) with a non-root user, container-aware JVM flags, and a healthcheck against `/api/health`.
- Zero absolute host paths exist anywhere in the repository.
