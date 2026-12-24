# poker-arena-web

Lightweight HTTP server, REST API, simulation orchestrator, neural training studio, and web analytics UI for the Poker
AI Arena.

Built on the JDK's `com.sun.net.httpserver.HttpServer` and a zero-dependency JSON codec (`MiniJson`) for instant startup
and minimal footprint.

---

## Running the Server

From the repository root:

```bash
mvn clean compile
mvn -pl poker-arena-web exec:java -Dexec.mainClass="io.pokerplatform.arena.ArenaWebApplication"
```

- **Default URL:** `http://localhost:8090`
- **Port configuration:** Pass `--port=9090` or set the `PORT` environment variable.
- **Model storage:** Trained `.nn` checkpoints are saved to and loaded from `./models/`.

---

## Module Architecture

```text
io.pokerplatform.arena
├── ArenaWebApplication         # Composition root: wires repositories, services & HTTP routes
├── bot/
│   └── BotFactory              # Adapts BotProfile + stored neural nets to BotRegistry
├── json/
│   └── MiniJson                # Dependency-free JSON parser & record serializer
├── model/                      # Domain entities & API DTOs
│   ├── BotProfile              # Thread-safe mutable bot entity (bankroll & lifetime stats)
│   ├── BotView / BotTypeInfo   # Public bot API views
│   └── SimulationRequest / SimulationSummary
├── repository/                 # Thread-safe in-memory & filesystem stores
│   ├── BotRepository           # Bot pool & attached neural networks (seeded with 4 bots)
│   ├── SimulationRepository    # Bounded history of the last 30 simulation runs
│   ├── DatasetRepository       # Bounded buffer of up to 20 gameplay logs + filter/preview
│   └── ModelRepository         # Safe ./models/*.nn persistence & inspection
├── simulation/                 # Cash & Sit-and-Go table runners
│   ├── SimulationService       # Request validation & mode dispatch
│   ├── SimulationSession       # Shared context: bots, telemetry, dataset capture, charts
│   ├── CashGameRunner          # Cash table loop with auto-rebuy & bankroll seating
│   ├── SitAndGoRunner          # Single-table & series SNG with blind schedules & payouts
│   ├── HandRunner              # Executes a single hand with illegal-action fallback
│   ├── DatasetCollector        # Buffers up to 25,000 decision samples per simulation
│   └── SimulationAnalytics     # HUD conversion, neural opponent reads & formatting
├── training/                   # Background NN training management
│   ├── TrainingService         # Single-threaded background job lifecycle & status
│   ├── TrainingConfigValidator # Pre-flight hyperparameter validation
│   ├── TrainingOpponentFactory # Resolves ARENA, MODEL, BUILTIN & ARCHETYPE bots
│   ├── TrainingMetadataProvider# Builds UI feature groups, bot catalog & presets
│   └── TrainingPreset          # Curated presets (BALANCED_V4, FAST_DEBUG, etc.)
└── web/                        # HTTP layer
    ├── HttpSupport             # CORS, JSON responses & 400/500 exception mapping
    ├── BotController           # /api/bot-types, /api/bots/**
    ├── SimulationController    # /api/simulations/**
    ├── TrainingController      # /api/training/**
    ├── TrainingRequestMapper   # Maps JSON payloads to TrainingConfig & DatasetFilter
    └── StaticAssetHandler      # Serves classpath /public/* assets
```

---

## REST API Reference

### Health & Bots

| Method   | Endpoint                  | Description                                                                                                    |
|:---------|:--------------------------|:---------------------------------------------------------------------------------------------------------------|
| `GET`    | `/api/health`             | Server health & current bot count.                                                                             |
| `GET`    | `/api/bot-types`          | Lists all available `BotType` strategies (`BALANCED`, `TAG`, `LAG`, `GTO_MATH`, `RANDOM`, `NEURAL`, `CUSTOM`). |
| `GET`    | `/api/bots`               | Lists all bots in the arena pool with bankrolls and lifetime stats.                                            |
| `POST`   | `/api/bots`               | Creates a new bot (`name`, `type`, `bankroll`, and optional `tightness`, `aggression`, `bluffFrequency`).      |
| `POST`   | `/api/bots/{id}/bankroll` | Tops up a bot's bankroll (`{"amount": 5000}`).                                                                 |
| `DELETE` | `/api/bots/{id}`          | Removes a bot (and any attached neural network) from the pool.                                                 |

### Simulations

| Method | Endpoint                | Description                                                                                                                                                                |
|:-------|:------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `POST` | `/api/simulations/run`  | Runs a `CASH` or `SNG` simulation for 2–10 selected `botIds`. Records HUD stats, chip trajectories, biggest pots, neural opponent reads, and saves a training dataset log. |
| `GET`  | `/api/simulations`      | Lists recent simulation summaries (up to 30).                                                                                                                              |
| `GET`  | `/api/simulations/{id}` | Fetches a specific simulation summary by ID.                                                                                                                               |

### AI Lab (Neural Network Training)

| Method   | Endpoint                          | Description                                                                                         |
|:---------|:----------------------------------|:----------------------------------------------------------------------------------------------------|
| `GET`    | `/api/training/metadata`          | Returns feature groups, selectable opponent catalog, saved models, datasets, presets, and defaults. |
| `GET`    | `/api/training/last-config`       | Returns the configuration of the most recent training run.                                          |
| `GET`    | `/api/training/status`            | Polls live `TrainingProgress` (stage, BB/100, losses, VPIP/PFR, action distribution, checkpoints).  |
| `POST`   | `/api/training/start`             | Validates `TrainingConfig`, resolves base model/datasets, and starts background training.           |
| `POST`   | `/api/training/stop`              | Signals graceful early stop (preserves best checkpoint so far).                                     |
| `GET`    | `/api/training/models`            | Lists `.nn` checkpoints in `./models` with layer dimensions and feature counts.                     |
| `POST`   | `/api/training/load`              | Loads a saved `.nn` file into the arena bot pool (`fileName`, `botName`, `bankroll`).               |
| `GET`    | `/api/training/datasets`          | Lists recorded simulation logs available for offline/hybrid training.                               |
| `POST`   | `/api/training/datasets/preview`  | Counts matching hands, samples, and phases for a `DatasetFilter`.                                   |
| `POST`   | `/api/training/datasets/generate` | Runs a quick simulation specifically to generate a new training log.                                |
| `DELETE` | `/api/training/datasets/{id}`     | Deletes a stored dataset log by ID.                                                                 |

---

## Frontend UI (`src/main/resources/public`)

- **`index.html` & `styles.css`:** Two-tab interface:
    1. **Arena & Simulations** (`app.js`): Bot creation, bankroll management, Cash/SNG configuration, preflop & postflop
       HUD tables, neural opponent classifications, interactive SVG trajectory/bar charts, and run history.
    2. **AI Lab: Neural Net** (`ai-lab.js`): Training studio supporting fresh or fine-tuned runs, custom feature
       subsets, weighted opponent mixes, log filtering, optimizer tuning, live learning curves, and one-click model
       registration.