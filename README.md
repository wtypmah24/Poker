# Hold'em Studio — Texas Hold'em Poker Platform

A modular, extensible No-Limit Texas Hold'em Poker platform built with Java 21, Maven, Spring Boot, WebSockets, React, TypeScript, and Docker.

All games use **virtual chips strictly for entertainment and AI experimentation**.

## Quick Start (Docker)

Run the entire platform (frontend + backend + engine + bots) on a single port:

```bash
docker compose up --build
```

Then open **http://localhost:8080**.

- Single externally exposed port: `8080`
- Frontend and backend share the exact same origin
- WebSocket endpoint: `ws://localhost:8080/poker/ws` (or `wss://` behind TLS)
- Health check: `GET /api/health`

## Module Structure

```text
.
├── pom.xml                  # Parent aggregator & plugin management
├── Dockerfile               # Multi-stage Java 21 build & minimal runtime
├── docker-compose.yml       # Single-port Compose setup
├── docs/
│   └── ARCHITECTURE.md      # Detailed architectural decisions & AI Arena guide
├── poker-engine/            # Pure Java 21 NL Hold'em library (ZERO runtime dependencies)
├── poker-bots/              # Bot API, RandomBot, RuleBasedBot, headless ArenaRunner
├── poker-frontend/          # React + TypeScript + Vite UI (built via frontend-maven-plugin)
└── poker-backend/           # Spring Boot WebSocket server & same-origin static host
```

## Key Features

- **Authoritative Pure-Java Poker Engine (`poker-engine`)**
  - Complete No-Limit Texas Hold'em rules: blinds, antes, dealer rotation, heads-up rules, fold/check/call/bet/raise/all-in, incomplete short all-in non-reopening rule, uncalled bet returns, side pots, split pots with odd-chip clockwise resolution, player eliminations, and rebuys.
  - Fast bitmask-based 5–7 card hand evaluator with Royal Flush through High Card, wheel straights (`A-2-3-4-5`), and exact kickers.
  - Deterministic execution via random seeds, structured `GameEvent` sealed interface, hidden-info-safe `PlayerView`, and `HandReplay.replay(...)`.
  - Tournament primitives: `BlindStructure`, `PrizeStructure`, and multi-table `TableBalancer`.
- **AI Bot Support & Future AI Arena (`poker-bots`)**
  - Clean `PokerBot` contract consuming strictly `PlayerView` (never sees opponent cards or internal engine state).
  - Built-in bots: `RandomBot` and `RuleBasedBot` (`TAG`, `LAG`, `BALANCED` profiles).
  - Headless `ArenaRunner` executing >3,000 hands/second without Spring, HTTP, or WebSockets.
- **Game Modes**
  - **Cash Games** (configurable blinds, stacks, 2–9 seats, rebuys, sit-out, add/remove bots).
  - **Sit & Go Tournaments** (configurable players, blind speed, eliminations, payouts).
  - **Multi-Table Tournaments (MTT)** (multiple tables, blind progression, live table balancing, table breaking, final table consolidation, standings, and payouts).
- **Backend (`poker-backend`)**
  - Spring Boot 3.4.3 serving compiled frontend static files from `/` on port `8080`.
  - Real-time JSON WebSocket protocol at `/poker/ws`.
  - Reconnection via persisted session tokens and automatic disconnect timeout handling.
  - Repository interfaces (`GameTableRepository`, `TournamentRepository`, `HandHistoryStore`) with in-memory implementations ready for future DB persistence.
- **Frontend (`poker-frontend`)**
  - Responsive dark casino UI with emerald felt oval table, 4-color deck toggle, synthesized Web Audio cues, side pots, action dock strictly driven by server `legalActions`, live action log, hand history + step-through replay viewer, and tournament standings/table switcher.

## Local Build & Tests

Requires Java 21+ and Maven 3.9+ (Node.js is automatically installed inside `poker-frontend/` by `frontend-maven-plugin`).

```bash
# Full build including frontend and all automated tests
mvn clean package

# Fast engine & bots simulation tests only (no Spring or Node required)
mvn -pl poker-engine,poker-bots test
```

## Using `poker-engine` Standalone

`poker-engine` and `poker-bots` have **zero framework dependencies** and can be embedded directly into any Java AI training harness or benchmark:

```java
List<PokerBot> bots = List.of(
    new RuleBasedBot("b1", "Atlas", RuleBasedBot.Profile.TAG, 11L),
    new RuleBasedBot("b2", "Nova", RuleBasedBot.Profile.LAG, 22L),
    new RandomBot("b3", "Rando", 33L)
);

ArenaRunner.ArenaResult result = ArenaRunner.simulateCashHands(bots, 10, 20, 2000, 10_000, 42L);
System.out.printf("Simulated %d hands in %d ms (%.0f hands/sec)%n",
    result.handsPlayed(), result.elapsedMillis(), result.handsPerSecond());
```
