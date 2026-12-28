# poker-bots

AI strategies, poker math utilities, and the Actor-Critic reinforcement learning framework for Texas Hold'em bots.

This module has **zero web or HTTP framework dependencies**. Every bot operates strictly against the engine's public
`PlayerView` contract, enforcing full information hiding (opponents' unrevealed hole cards and internal deck state are
never accessible).

---

## Module Architecture

```text
io.pokerplatform
├── bots/                         # Heuristic, math, random bots & bot registry
│   ├── PokerBot                  # Core bot contract: id(), name(), style(), decide(PlayerView)
│   ├── HandEventObserver         # Optional completed-hand event hook for live trackers
│   ├── BotType                   # Canonical enum of bot styles & descriptors
│   ├── BotRegistry               # Central factory & neural checkpoint auto-discovery
│   ├── PokerMath                 # Shared preflop/postflop evaluators & Monte Carlo equity
│   ├── HeuristicConfig / Engine  # Parameterized decision engine shared by heuristic bots
│   ├── RuleBasedBot              # Preset TAG / LAG / BALANCED profiles
│   ├── ConfigurableBot           # Slider-driven custom bot (tightness, aggression, bluff)
│   ├── GtoMathBot                # Adaptive GTO + Exploitative EV optimizer (v3)
│   ├── RandomBot                 # Uniform legal-action baseline
│   └── ArenaRunner               # Headless zero-overhead cash simulation runner
└── nn/                           # Neural network, feature pipeline & training framework
    ├── FeatureExtractor          # Named 54-feature state encoder & 6-bucket action mapper
    ├── OpponentTracker           # Online EMA HUD tracker & archetype classifier
    ├── ActorCriticNetwork        # Decoupled 2-tower MLP + Adam + KL anchor
    ├── NetworkCodec              # Binary checkpoint serializer/loader (v1, v2, v3)
    ├── NeuralPokerBot            # PokerBot implementation backed by ActorCriticNetwork
    ├── ArchetypeBots             # Exploitable training opponents (Station, Nit, Maniac, Trapper)
    ├── TrainingModels            # Config, dataset, optimizer & progress DTO records
    └── NeuralTrainer             # Training orchestrator (Offline, Online RL, Hybrid)
        ├── OfflineTrainer        # Supervised BC / Offline Actor-Critic dataset epochs
        ├── OnlineRlTrainer       # Stage 1 (league/warmup) + Stage 2 (self-play pool)
        ├── ModelEvaluator        # Multi-block rotating-seat benchmark harness
        ├── OpponentResolver      # Weighted opponent mixes, leagues & warmup teachers
        └── TrainingProgressTracker
```

---

## Bot Catalog (`BotType`)

| Type       | Implementation    | Description                                                                                                                                                                                                                                                                                 |
|:-----------|:------------------|:--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BALANCED` | `RuleBasedBot`    | Well-rounded heuristic bot with pot-odds awareness.                                                                                                                                                                                                                                         |
| `TAG`      | `RuleBasedBot`    | Tight-Aggressive: selective starting hands, strong value betting.                                                                                                                                                                                                                           |
| `LAG`      | `RuleBasedBot`    | Loose-Aggressive: wider ranges and higher bluff/raise frequency.                                                                                                                                                                                                                            |
| `CUSTOM`   | `ConfigurableBot` | Parameterized via `tightness`, `aggression`, and `bluffFrequency` in `[0.05, 0.95]`.                                                                                                                                                                                                        |
| `GTO_MATH` | `GtoMathBot`      | Adaptive GTO + Exploitative EV bot: uses `OpponentTracker` (`VPIP`, `PFR`, street fold & aggression) to calibrate Monte Carlo ranges (`240` rollouts) and evaluates postflop EV across `Fold`, `Check`, `Call`, `Bet (33/55/80/120%)`, `Raise (65/100%)`, and `All-In` with Softmax mixing. |
| `RANDOM`   | `RandomBot`       | Uniformly samples legal actions with bounded pot sizing.                                                                                                                                                                                                                                    |
| `NEURAL`   | `NeuralPokerBot`  | Uses a trained `ActorCriticNetwork` loaded from memory, `./models/*.nn`, or `/models/neural-bot.nn`.                                                                                                                                                                                        |

---

## Adaptive Math & EV Bot (`GtoMathBot` v3)

`GtoMathBot` bridges pure math baselines and exploitative play without any neural weights:

1. **Shared Opponent Modeling (`OpponentTracker` + `HandEventObserver`):**
    - Tracks `VPIP`, `PFR`, `FlopFold`, `Turn/RiverFold`, `FlopAggro`, and `Turn/RiverAggro` from `PlayerView` (and
      completed-hand `GameEvent`s in Arena/Training).
    - Every opponent adjustment is blended with a neutral GTO prior via `confidence = min(1.0, hands / 30.0)`.
2. **VPIP-Calibrated Monte Carlo Equity (`PokerMath.estimateRangeFilteredEquity`):**
    - Tight tables (`VPIP ~ 12%`) raise the preflop rejection cutoff so Monte Carlo doesn't overestimate equity against
      Nits; loose tables (`VPIP ~ 45%`) keep wide hands in villain's range.
3. **Postflop Expected Value (EV) Optimizer:**
    - Evaluates chip EV for `Fold` (`0`), `Check` (realized equity × pot), `Call` (equity adjusted by villain's street
      aggression + draw implied odds), candidate `Bet` sizes (`33%, 55%, 80%, 120%` pot), candidate `Raise` sizes
      (`65%, 100%` pot), and `All-In`:
        - `EV(Bet b) = FE(b) * P + (1 - FE(b)) * (E_called(b) * (P + 2b) - b)`
        - `FE(b)` blends GTO sizing fold equity with observed street fold rates, board texture (`wet` vs `dry`), preflop
          initiative, and multiway decay.
        - `E_called(b)` models range contraction when a bet/raise is called so bluffs do not assume full showdown
          equity.
    - Selects via **Softmax mixing** over actions within `3.5%` of pot from `maxEV`, ensuring natural mixed strategies
      on close spots while locking in strictly dominant EV plays.

---

## Neural Network Architecture (`ActorCriticNetwork`)

### 1. Decoupled Two-Tower MLP

Both the **Actor** (policy head) and **Critic** (state-value baseline) are independent 2-hidden-layer Multi-Layer
Perceptrons (`MlpTower`):

```text
State Vector x [inputDim]
   ├──► Actor Tower:  FC(hidden1) -> LeakyReLU -> FC(hidden2) -> LeakyReLU -> Logits[6] -> MaskedSoftmax(T) -> π(a|s)
   └──► Critic Tower: FC(hidden1) -> LeakyReLU -> FC(hidden2) -> LeakyReLU -> Scalar Value V(s)
```

- **Why decoupled?** Sharing trunk weights between policy and value heads often causes noisy value-error gradients (from
  high-variance poker outcomes) to destabilize action probabilities. Separate towers allow the Critic to learn
  aggressively (`criticLrScale = 2.0`) while the Actor updates conservatively (`actorLrScale = 0.25`).
- **Legacy `v1` support:** Checkpoints saved in format `v1` (`sharedCritic = true`) share hidden layers for inference
  and remain playable alongside `v2`/`v3` models.
- **Activations & initialization:** Hidden layers use **LeakyReLU** (`slope = 0.05`) with He initialization; output
  heads use scaled Xavier initialization (`0.5 * sqrt(2 / (fanIn + fanOut))`) so initial policy distributions start
  near-uniform.

### 2. Policy Inference & Action Masking

1. `FeatureExtractor.legalActionMask(view, allowDeepAllIn)` produces a 6-element boolean mask of legal actions.
2. Illegal action logits are excluded before softmax (`maskedSoftmax`), and legal logits are divided by temperature
   `T >= 0.1`:
    - Lower `T` (`0.25–0.55`) sharpens the policy toward high-probability actions during evaluation/play.
    - Higher `T` (`0.85 -> 0.50`) encourages exploration during early RL training.
3. Actions are sampled stochastically from `π(a|s)` to preserve mixed-strategy randomization.

### 3. Loss Functions, Regularization & Optimizer

Every mini-batch update computes gradients across all recorded `TrainingStep`s in `trainInternal(...)`:

- **Critic Update (Value Baseline):**
    - Loss: `L_v = 0.5 * (V(s) - R)^2`, with error clamped to `[-5.0, +5.0]` to prevent outlier 100+ BB coolers from
      exploding weights.
- **Actor Update (Advantage Policy Gradient + Entropy + KL Anchor):**
    - **RL Mode:** `A(s, a) = clamp(R - V(s), -5.0, +5.0)`. Policy loss: `-log π(a|s) * A(s, a)`.
    - **Supervised / Imitation Mode:** Replaces advantage with rarity-weighted imitation multipliers (`0.35` for Fold,
      `1.5` for Check/Call, `2.0` for Bet/Raise/All-In) so frequent folds do not drown out aggressive value/bluff lines.
    - **Entropy Bonus (`entropyCoef`, default `0.015`):** Penalizes premature deterministic collapse by adding entropy
      gradients `entropyCoef * π(k) * (log π(k) + H(π))`.
    - **KL-Divergence Anchor (`klCoef`, default `0.16`):** When `refAnchor != null`, adds `KL(π || π_ref)` gradients
      against a frozen reference snapshot (created after imitation warmup or offline pretraining). This anchors the RL
      policy so self-play/RL exploitation improves EV without forgetting fundamental preflop/postflop structure.
- **Adam Optimizer & Stability Controls:**
    - Separate Adam first/second moments (`β1 = 0.9`, `β2 = 0.999`, `ε = 1e-8`) for Actor and Critic.
    - Decoupled L2 weight decay (`weightDecay = 1e-4` on hidden layers, `policyWeightDecay = 0.003` on policy logits to
      discourage extreme logit saturation).
    - Global L2 gradient norm clipping (`actorGradClip = 1.0`, `criticGradClip = 2.0`).

---

## State Representation (`FeatureExtractor`)

### Named Feature Vector (`54` dimensions by default)

Every trained model embeds its exact `featureNames` list in its checkpoint. At runtime,
`FeatureExtractor.buildIndexMap(modelFeatures)` and `project(...)` map the full 54-dimensional vector onto any model's
schema—allowing older 36-feature `v1` models or custom feature-ablated models to run side by side.

| Group (`FEATURE_GROUPS`) | Dims | Features & Normalization                                                                                                                                                                                                                     |
|:-------------------------|:----:|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `phase`                  |  4   | One-hot street flags (`PRE_FLOP`, `FLOP`, `TURN`, `RIVER`).                                                                                                                                                                                  |
| `hole`                   |  7   | `hi_rank`, `lo_rank`, `gap` normalized by `(rank - 2) / 12`; `paired`, `suited`, `connected` (`gap <= 2`), Chen `preflop_strength` in `[0, 1]`.                                                                                              |
| `hand`                   |  10  | `cat_norm` (`ordinal / 9`), cumulative hand flags (`>= ONE_PAIR` .. `>= FULL_HOUSE`), `matches_board`, `top_pair_or_overpair`, `top_pair_good_kicker` (`kicker >= Ten`).                                                                     |
| `draws`                  |  2   | Binary `draw.flush` (4 to a flush) and `draw.straight` (4 cards in a 5-card straight window, including A-2-3-4-5).                                                                                                                           |
| `board`                  |  5   | `size_norm` (`boardSize / 5`), `paired`, `max_suit_norm`, `flush_danger` (`maxSuit >= 3`), `connected`.                                                                                                                                      |
| `mc`                     |  3   | Uniform Monte Carlo `equity` (`mcTrials` rollouts on flop+; falls back to preflop strength preflop), `equity - pot_odds`, and `equity * (inHand / maxSeats)`.                                                                                |
| `pot_stack`              |  11  | `stack.my_bb` (`/200`), `pot.bb` (`/200`), `bet.to_call_bb` (`/100`), `pot_odds`, `spr` (`/20`), `street_contrib_bb` (`/100`), `can_call`, `can_aggro`, `short_push_fold` (`<= 15 BB`), `preflop_tier` (`0 / 0.33 / 0.66 / 1.0`), `was_pfa`. |
| `table_pos`              |  4   | `in_hand_ratio`, `active_ratio`, `dist_from_btn` (clockwise distance normalized to `[0, 1]`), `is_multiway` (`>= 3` players in hand).                                                                                                        |
| `opp_hud`                |  8   | Average stats of active opponents from `OpponentTracker`: `avg_vpip`, `avg_pfr`, `avg_flop_fold`, `avg_flop_aggro`, `avg_turn_river_fold`, `avg_turn_river_aggro`, `avg_wtsd`, `confidence`.                                                 |

### Discrete Action Space (`6` buckets)

| Bucket | Label         | Execution (`toPlayerAction`)                        | Reverse Mapping (`mapActionToBucket`) |
|:------:|:--------------|:----------------------------------------------------|:--------------------------------------|
|  `0`   | Fold          | `FOLD` (only legal if `!canCheck`)                  | `ActionType.FOLD`                     |
|  `1`   | Check / Call  | `CHECK` if possible, else `CALL`                    | `ActionType.CHECK` or `CALL`          |
|  `2`   | Bet / Raise S | `0.38 × pot` (`currentBet + 0.38 × pot` for raises) | `amount / (pot + currentBet) < 0.55`  |
|  `3`   | Bet / Raise M | `0.75 × pot`                                        | `0.55 <= ratio < 0.95`                |
|  `4`   | Bet / Raise L | `1.25 × pot`                                        | `ratio >= 0.95`                       |
|  `5`   | All-In        | `ALL_IN`                                            | `ActionType.ALL_IN`                   |

- **Deep-stack All-In guard (`allowDeepAllIn = false`):** Bucket `5` is masked out whenever `canAggro` is true and
  `myStack > 3 × pot` and `toCall < 0.35 × myStack`. This prevents early RL exploration from spamming unprovoked 100 BB
  open-shoves.

---

## Live Opponent Modeling (`OpponentTracker`)

Both `NeuralPokerBot` (when `opp.*` features are enabled) and `GtoMathBot` maintain an online `OpponentTracker`:

- **Live & Post-Hand Tracking:** Updates incrementally from `PlayerView` during a hand (`observeView`) and reconciles
  exact per-hand actions from `GameEvent`s once the hand ends (`observeHandEvents`).
- **Adaptive EMA Smoothing:**
    - Early sample warmup (`hands < 15`): `alpha = 1.0 / (hands + 4.0)` so stats adapt quickly without extreme 1-hand
      swings.
    - Steady state: `alpha = 0.05` (`1.4x` for flop actions, `1.5x` for turn/river actions since postflop streets occur
      less often).
    - `confidence = min(1.0, avgObservedHands / 30.0)`.
- **Archetype Classification (`getTrackedReads`):**
    - `< 10` hands: `Observing (<10h)`
    - `VPIP >= 45%`, `PFR <= 8%`, `FlopFold >= 52%`: `Limp-Trapper`
    - `VPIP >= 44%`, `PFR >= 25%`, `TR Aggro >= 42%`: `Maniac`
    - `VPIP >= 40%`, `FlopFold <= 35%`, `TR Fold <= 35%`: `Calling Station`
    - `VPIP <= 14%`: `Nit`
    - `VPIP <= 28%`, `PFR >= 12%`: `GTO / TAG`
    - Otherwise: `LAG / Loose`

---

## Training Pipelines (`NeuralTrainer`)

`NeuralTrainer.train(cfg, context, stopFlag, onProgress)` supports three end-to-end training modes:

### Mode 1: `ONLINE_RL`

1. **Optional Imitation Warmup (`imitationWarmup = true`):**
    - For the first `warmupRatio` (default `33%`) of Stage 1 hands, decisions are guided by a teacher bot
      (`warmupTeacher`, defaulting to `GtoMathBot`) at `warmupTemp = 0.70`, trained via `trainSupervisedBatch` with
      `warmupLrMultiplier = 2.0`, `warmupEntropyCoef = 0.01`, and `warmupBatchHands = 16`.
    - At the end of warmup, if `useKlAnchor = true`, the network is cloned into `refAnchor` to stabilize subsequent RL
      updates.
2. **Stage 1 (`STAGE_1_VS_HEURISTIC`):**
    - Remaining Stage 1 hands train with Actor-Critic RL (`onlineBatchHands = 32`) against either custom weighted
      `selectedOpponents` or a preset league:
        - `ADAPTIVE_LEAGUE`: cycles tables between `GtoMathBot`, `AlphaHoldem-v2` / `Limp-Trapper`, and a mixed table of
          `GtoMathBot + CallingStation + Nit + Maniac`.
        - `MIXED_PRO`: `GtoMathBot` + `LAG` + `TAG`.
        - `MIXED`: `TAG` + `BALANCED` + `LAG`.
3. **Stage 2 (`STAGE_2_SELF_PLAY`):**
    - Maintains a rolling pool of past learner snapshots (`selfPlayPoolSize = 6`, updated every
      `selfPlaySnapshotInterval` hands).
    - Each table seat independently samples a historical self-play snapshot with probability
      `selfPlaySnapshotProb = 0.40` (played at `selfPlayTemp = 0.55`) or a Stage 1 anchor opponent—preventing strategy
      cycling and catastrophic forgetting.
4. **Reward Shaping & Schedules:**
    - Every hand played yields terminal reward
      `clamp((postStack - preStack) / (rewardScaleBb * BB), -rewardClip, +rewardClip)` (defaults: `10 BB` scale,
      `[-5, +5]` clip), assigned to every decision step in that hand's trajectory.
    - Tables reset seats every `sessionLength` (`150`) hands to rotate positions and opponent lineups; stacks below
      `50%` are automatically topped up between hands.
    - Learning rate decays linearly: `lr * max(0.05, 1 - lrDecayFactor * progress)`.
    - Exploration temperature anneals linearly from `tempStart` (`0.85`) to `tempEnd` (`0.50`).

### Mode 2: `OFFLINE_ONLY`

- Trains for `datasetEpochs` over filtered `DatasetSample`s using either:
    - `SUPERVISED_BC` (Behavioral Cloning onto recorded actions), or
    - `OFFLINE_AC` (Reward-weighted Offline Actor-Critic).

### Mode 3: `OFFLINE_PRETRAIN_THEN_RL`

- Runs `OfflineTrainer` over selected gameplay logs, snapshots the pretrained weights as the KL anchor (`refAnchor`),
  and then runs `OnlineRlTrainer` to optimize against live tables.

### Fine-Tuning Existing Checkpoints

- Supplying `TrainingContext.baseModel` clones an existing `.nn` checkpoint, **preserving its exact `inputDim`,
  `hidden1`, `hidden2`, `featureNames`, and `allowDeepAllIn`**, and sets it as the initial KL anchor.

---

## Evaluation, VPIP Gating & Serialization

- **Benchmark Evaluation (`ModelEvaluator`):** Every `evalInterval` hands (and after each offline epoch), the candidate
  network plays `evalHands` hands split into `evalBlockLength`-hand blocks with rotating table seats against
  `evalOpponents` (or the default `GtoMathBot + Balanced + Trapper/v2` benchmark).
- **VPIP Gating (`gateByVpip = true`):** A checkpoint only replaces `bestNet` if its evaluation `VPIP` lies inside
  `[vpipMin, vpipMax]` (default `12%–32%`). This prevents degenerate policies (such as folding 98% of hands to minimize
  variance) from being crowned "best" during noisy short evals.
- **Checkpoints (`NetworkCodec`):** Saves self-describing `.nn` binary files (`MAGIC = 0x504B4E4E`,
  `FORMAT_VERSION = 3`) storing `featureNames`, `allowDeepAllIn`, layer dimensions, and all Actor/Critic weights &
  biases.

---

## Hyperparameter Tuning & Troubleshooting

### 1. Recommended Training Recipes

#### A. Balanced Adaptive Bot (Heads-Up or 6-Max Default)

Best all-around configuration when training from scratch against `ADAPTIVE_LEAGUE`:

- **Architecture:** `hidden1 = 128`, `hidden2 = 64`, `allowDeepAllIn = false`
- **Schedule:** `stage1Hands = 4000`, `stage2Hands = 6000`, `imitationWarmup = true`, `warmupRatio = 0.33`
- **Optimizer:** `learningRate = 0.0008`, `actorLrScale = 0.25`, `criticLrScale = 2.0`, `entropyCoef = 0.015`,
  `useKlAnchor = true`, `klCoef = 0.16`
- **Self-Play:** `selfPlaySnapshotProb = 0.40`, `selfPlayPoolSize = 6`, `selfPlayTemp = 0.55`
- **Selection:** `gateByVpip = true`, `vpipMin = 12`, `vpipMax = 32`

#### B. Fast Smoke Test (~Seconds)

For verifying feature subsets or reward changes quickly before a long run:

- **Architecture:** `hidden1 = 64`, `hidden2 = 32`
- **Schedule:** `stage1Hands = 400`, `stage2Hands = 200`, `evalInterval = 200`, `evalHands = 120`
- **Speedups:** `trainMcTrials = 16`, `evalMcTrials = 32` (or disable `mc` feature group)
- **Selection:** `gateByVpip = false` (short runs may drift outside normal VPIP bands early)

#### C. Deep Self-Play (Stronger Mixed-Strategy Play)

Higher capacity network for longer runs once warmup stability is verified:

- **Architecture:** `hidden1 = 256`, `hidden2 = 128`
- **Schedule:** `stage1Hands = 3000`, `stage2Hands = 15000`, `tempStart = 0.80`, `tempEnd = 0.45`
- **Optimizer:** `learningRate = 0.0005`, `entropyCoef = 0.012`, `klCoef = 0.12`, `onlineBatchHands = 48`
- **Self-Play:** `selfPlaySnapshotProb = 0.65`, `selfPlayPoolSize = 10`, `selfPlayTemp = 0.55`

#### D. Log Pretrain → RL Fine-Tune (`OFFLINE_PRETRAIN_THEN_RL`)

Useful when you have winning simulation logs (e.g., filtered to `GTO_MATH` or winning showdown hands):

- **Offline Phase:** `offlineAlgorithm = "SUPERVISED_BC"`, `datasetEpochs = 3–5`, `datasetBatchSize = 64`,
  `datasetLearningRate = 0.001`
- **Online RL Phase:** Set `imitationWarmup = false` (offline BC already warmed up the policy), keep
  `useKlAnchor = true` (`klCoef = 0.18`), and run `stage1Hands = 2000`, `stage2Hands = 3000`.

### 2. Troubleshooting Guide (Symptom → Fix)

| Observed Symptom                                                              | Likely Cause                                                                              | Parameters to Adjust                                                                                                                                                                                                                                                          |
|:------------------------------------------------------------------------------|:------------------------------------------------------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Bot becomes an ultra-tight Nit (`VPIP < 10%`, folds almost everything)**    | Variance punishment in RL makes folding look "safe" while the Critic is still inaccurate. | Increase `entropyCoef` (`0.015 → 0.025`), raise `klCoef` (`0.16 → 0.25`), increase `warmupRatio` (`0.33 → 0.45`), enable `gateByVpip = true` (`vpipMin = 14`), or raise `tempStart` (`0.85 → 1.0`).                                                                           |
| **Bot becomes a Maniac / spams All-In (`VPIP > 45%`, high fold/bust rate)**   | `allowDeepAllIn = true` early in training, or entropy/LR too high for Actor.              | Keep `allowDeepAllIn = false`, lower `actorLrScale` (`0.25 → 0.15`), lower `learningRate` (`0.0008 → 0.0004`), increase `policyWeightDecay` (`0.003 → 0.005`), or tighten `vpipMax` (`32 → 28`).                                                                              |
| **Eval `BB/100` climbs in Stage 1, then crashes in Stage 2**                  | Policy drifts away from fundamentals during self-play or overfits to recent snapshots.    | Increase `klCoef` (`0.16 → 0.24`), lower `selfPlaySnapshotProb` (`0.65 → 0.35`) so anchor bots remain in the table mix, and increase `selfPlayPoolSize` (`6 → 10`).                                                                                                           |
| **Policy & Value loss oscillate wildly**                                      | Batch size too small for poker variance, or learning rate / reward clip too aggressive.   | Increase `onlineBatchHands` (`32 → 64`), lower `learningRate` (`0.0008 → 0.0004`), reduce `rewardClip` (`5.0 → 3.0`), or raise `rewardScaleBb` (`10.0 → 15.0`).                                                                                                               |
| **Critic underfits (`valueLoss` stays flat / high)**                          | Critic cannot track changing policy returns fast enough.                                  | Raise `criticLrScale` (`2.0 → 3.0`) and `criticGradClip` (`2.0 → 3.0`), or reduce `actorLrScale` so the policy moves more slowly than the value baseline.                                                                                                                     |
| **Bot plays great against `GTO_MATH` but loses to `Limp-Trapper` / `Maniac`** | Training pool lacks opponent diversity or `opp_hud` features are disabled.                | Train with `ADAPTIVE_LEAGUE` (or custom weighted mix including `ARCHETYPE:LIMP_TRAPPER`, `ARCHETYPE:MANIAC`, `ARCHETYPE:CALLING_STATION`), ensure `opp_hud` is enabled, and raise `sessionLength` (`150 → 200+`) so `OpponentTracker` builds high confidence (`>= 30` hands). |
| **Training runs too slowly**                                                  | Monte Carlo equity rollouts (`mc.*`) dominate CPU time on postflop streets.               | Lower `trainMcTrials` (`64 → 16–32`) and `evalMcTrials` (`90 → 40`), or disable the `mc` feature group for ultra-fast experimentation.                                                                                                                                        |
| **Fine-tuning forgets previous model strengths immediately**                  | `klCoef` is disabled or `learningRate` is too high for an already converged checkpoint.   | Ensure `useKlAnchor = true` (`klCoef = 0.20–0.30`), disable `imitationWarmup = false`, and cut `learningRate` by `2x–3x` (e.g., `0.0003`).                                                                                                                                    |

### 3. Key Hyperparameter Safe Ranges

| Parameter          | Default  |  Practical Range  | Effect                                                                          |
|:-------------------|:--------:|:-----------------:|:--------------------------------------------------------------------------------|
| `learningRate`     | `0.0008` | `0.0003 – 0.0015` | Base step size before Actor/Critic multipliers and `lrDecayFactor`.             |
| `actorLrScale`     |  `0.25`  |   `0.15 – 0.50`   | Keeps policy updates smooth relative to the Critic.                             |
| `criticLrScale`    |  `2.0`   |    `1.5 – 4.0`    | Lets `V(s)` track policy shifts quickly to reduce advantage noise.              |
| `entropyCoef`      | `0.015`  |  `0.005 – 0.030`  | Higher values preserve mixed strategies; lower values sharpen play.             |
| `klCoef`           |  `0.16`  |   `0.08 – 0.30`   | Strength of pull toward `refAnchor` (warmup or base model).                     |
| `onlineBatchHands` |   `32`   |     `16 – 64`     | Larger batches smooth poker variance at the cost of fewer updates per 1k hands. |
| `trainMcTrials`    |   `64`   |     `0 – 120`     | Postflop equity accuracy vs. hands/second throughput.                           |
| `evalHands`        |  `200`   |    `160 – 600`    | Poker evals are noisy; increase `evalHands` for reliable checkpoint selection.  |

---

## Running Tests & Extending

```bash
mvn -pl poker-bots test
```

- **Add a new built-in bot:** Add a constant to `BotType`, implement `PokerBot` (and `HandEventObserver` if it tracks
  completed hands), and handle the enum branch in `BotRegistry.create(...)`.
- **Add a new NN feature:** Add an entry to `FeatureExtractor.Feature`, populate `f[Feature.MY_FEATURE.ordinal()]` in
  `FeatureExtractor`, and existing `.nn` models will remain compatible via `buildIndexMap` / `project`.