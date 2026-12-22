import React, { useEffect, useMemo, useState } from 'react';
import { BotDescriptor, HandReplayDto, HandSummary, HudStats, SeatDto, TableViewDto, TournamentSummary } from '../types';
import { BotSelectOptions } from './BotSelectOptions';
import { PlayingCard } from './PlayingCard';
import { formatAf, formatPercent, formatSigned, PlayerStatsPanel } from './PlayerStatsPanel';

interface PokerTableViewProps {
  table: TableViewDto;
  tournament: TournamentSummary | null;
  handHistory: HandSummary[];
  handReplay: HandReplayDto | null;
  botCatalog: BotDescriptor[];
  fourColor: boolean;
  onAction: (action: string, amount?: number) => void;
  onBackToLobby: () => void;
  onLeaveSeat: () => void;
  onDeleteTable: () => void;
  onJoinSeat: (seatIndex?: number) => void;
  onRebuy: (amount: number) => void;
  onSitOut: (sitOut: boolean) => void;
  onAddBot: (botType: string, seatIndex?: number) => void;
  onRemoveBot: (seatIndex: number) => void;
  onStartHand: () => void;
  onLoadHistory: () => void;
  onLoadReplay: (handNumber: number) => void;
  onCloseReplay: () => void;
  onSwitchTable: (tableId: string) => void;
}

type SideTab = 'log' | 'stats' | 'history' | 'controls' | 'tournament';

function getSeatPosition(visualIndex: number, maxSeats: number): { left: string; top: string } {
  // Elliptical seat layout with seat 0 anchored at bottom-center for hero comfort
  const angleOffset = Math.PI / 2;
  const angle = angleOffset + (visualIndex / maxSeats) * Math.PI * 2;
  const rx = maxSeats <= 2 ? 38 : maxSeats <= 6 ? 43 : 45;
  const ry = maxSeats <= 2 ? 36 : 41;
  const x = 50 + Math.cos(angle) * rx;
  const y = 50 + Math.sin(angle) * ry;
  return { left: `${x.toFixed(1)}%`, top: `${y.toFixed(1)}%` };
}

function fmt(n: number): string {
  return n.toLocaleString('en-US');
}

function fmtSeconds(sec: number): string {
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${m}:${String(s).padStart(2, '0')}`;
}

export const PokerTableView: React.FC<PokerTableViewProps> = ({
  table,
  tournament,
  handHistory,
  handReplay,
  botCatalog,
  fourColor,
  onAction,
  onBackToLobby,
  onLeaveSeat,
  onDeleteTable,
  onJoinSeat,
  onRebuy,
  onSitOut,
  onAddBot,
  onRemoveBot,
  onStartHand,
  onLoadHistory,
  onLoadReplay,
  onCloseReplay,
  onSwitchTable,
}) => {
  const [sideTab, setSideTab] = useState<SideTab>(table.tournamentId ? 'tournament' : 'log');
  const [selectedBotType, setSelectedBotType] = useState('BALANCED');
  const [betAmount, setBetAmount] = useState<number>(0);
  const [replayStep, setReplayStep] = useState(0);
  const [confirmDeleteTable, setConfirmDeleteTable] = useState(false);

  const heroSeat = useMemo(
    () => table.seats.find((s) => s.playerId === table.viewerPlayerId) ?? null,
    [table.seats, table.viewerPlayerId],
  );
  const isMyTurn = Boolean(table.viewerPlayerId && table.activePlayerId === table.viewerPlayerId && table.phase !== 'HAND_COMPLETE');
  const isBetweenHands = table.phase === 'WAITING' || table.phase === 'HAND_COMPLETE';
  const eligibleCount = useMemo(
    () => table.seats.filter((s) => s.stack > 0 && !s.sitOutNextHand && s.status !== 'ELIMINATED').length,
    [table.seats],
  );
  const hasOpenSeat = table.seats.length < table.maxSeats;
  const canJoinNow = !table.isSeated && table.mode === 'CASH' && hasOpenSeat && isBetweenHands;
  const canDealHand = isBetweenHands && eligibleCount >= 2;
  const legal = table.legalActions;

  const sliderMin = legal.canBet ? legal.minBet : legal.canRaise ? legal.minRaise : 0;
  const sliderMax = legal.canBet ? legal.maxBet : legal.canRaise ? legal.maxRaise : 0;

  useEffect(() => {
    if (isMyTurn && (legal.canBet || legal.canRaise)) {
      setBetAmount(sliderMin);
    }
  }, [isMyTurn, table.handNumber, table.phase, sliderMin, legal.canBet, legal.canRaise]);

  useEffect(() => {
    if (handReplay) {
      setReplayStep(0);
    }
  }, [handReplay]);

  // Rotate seats so viewer (if seated) sits at bottom-center (visual slot 0)
  const heroRotation = heroSeat ? heroSeat.seatIndex : 0;
  const seatByIndex = useMemo(() => {
    const map = new Map<number, SeatDto>();
    for (const s of table.seats) {
      map.set(s.seatIndex, s);
    }
    return map;
  }, [table.seats]);

  const winningCardSet = useMemo(() => {
    const set = new Set<string>();
    if (table.phase === 'HAND_COMPLETE' || table.phase === 'SHOWDOWN') {
      for (const sh of table.showdownHands) {
        if (sh.totalWon > 0) {
          sh.bestFive.forEach((c) => set.add(c));
        }
      }
    }
    return set;
  }, [table.phase, table.showdownHands]);

  const showdownByPlayer = useMemo(() => {
    const map = new Map<string, (typeof table.showdownHands)[number]>();
    for (const sh of table.showdownHands) {
      map.set(sh.playerId, sh);
    }
    return map;
  }, [table.showdownHands]);

  const statsByPlayer = useMemo(() => {
    const map = new Map<string, HudStats>();
    for (const st of table.playerStats ?? []) {
      map.set(st.playerId, st);
    }
    return map;
  }, [table.playerStats]);

  const playerStatsList = table.playerStats ?? [];

  const applyPreset = (fraction: number) => {
    if (sliderMax <= 0) return;
    const basePot = Math.max(table.bigBlind, table.totalPot);
    const target = Math.round(table.currentBet + basePot * fraction);
    setBetAmount(Math.max(sliderMin, Math.min(sliderMax, target)));
  };

  return (
    <div className="table-layout">
      <div className="table-stage">
        <div className="table-topbar">
          <button className="btn btn-ghost btn-sm" onClick={onBackToLobby}>
            ← Lobby
          </button>
          <div className="table-title-block">
            <h2>{table.name}</h2>
            <div className="table-subline">
              <span className="pill pill-emerald">{table.mode}</span>
              <span>
                Blinds {table.smallBlind}/{table.bigBlind}
                {table.ante > 0 ? ` (ante ${table.ante})` : ''}
              </span>
              <span>•</span>
              <span>Hand #{table.handNumber}</span>
              {table.tournamentLevel > 0 && (
                <>
                  <span>•</span>
                  <span className="tournament-clock">
                    Level {table.tournamentLevel} ({fmtSeconds(table.tournamentNextLevelSeconds)})
                  </span>
                </>
              )}
              <span>•</span>
              <span>{table.spectatorCount} watching</span>
              {!table.isSeated && <span className="pill spectator-pill">Spectator</span>}
            </div>
          </div>
          <div className="table-topbar-actions">
            {!table.isSeated && table.mode === 'CASH' && hasOpenSeat && (
              <button
                className="btn btn-primary btn-sm"
                disabled={!isBetweenHands}
                title={isBetweenHands ? 'Take an open seat and play' : 'You can only join between hands'}
                onClick={() => onJoinSeat()}
              >
                {isBetweenHands ? 'Take Seat' : 'Join Between Hands'}
              </button>
            )}
            {canDealHand && (
              <button className="btn btn-secondary btn-sm" onClick={onStartHand}>
                Deal Hand
              </button>
            )}
            {table.isSeated && table.mode === 'CASH' && (
              <button className="btn btn-danger-ghost btn-sm" onClick={onLeaveSeat}>
                Leave
              </button>
            )}
          </div>
        </div>

        <div className="felt-container">
          <div className="poker-rail">
            <div className="poker-felt">
              <div className="felt-brand">HOLD&apos;EM STUDIO</div>

              {/* Center pot & community cards */}
              <div className="table-center">
                <div className="pot-cluster">
                  {table.totalPot > 0 && (
                    <div className="pot-pill main-pot">
                      <span className="chip-icon" />
                      <span>Pot {fmt(table.totalPot)}</span>
                    </div>
                  )}
                  {table.pots.length > 1 && (
                    <div className="side-pots">
                      {table.pots.map((p, idx) => (
                        <span key={idx} className="side-pot-tag">
                          {idx === 0 ? 'Main' : `Side ${idx}`}: {fmt(p.amount)}
                        </span>
                      ))}
                    </div>
                  )}
                </div>

                <div className="community-row">
                  {Array.from({ length: 5 }).map((_, idx) => {
                    const card = table.communityCards[idx];
                    return card ? (
                      <PlayingCard
                        key={`${idx}-${card}`}
                        code={card}
                        size="lg"
                        fourColor={fourColor}
                        highlighted={winningCardSet.has(card)}
                      />
                    ) : (
                      <div key={idx} className="card-slot" />
                    );
                  })}
                </div>

                <div className="phase-strip">
                  {table.phase === 'WAITING'
                    ? 'Waiting for players...'
                    : table.phase === 'HAND_COMPLETE' && table.winnerIds.length > 0
                      ? `Hand #${table.handNumber} complete`
                      : table.phase.replace('_', ' ')}
                </div>
              </div>

              {/* Seats */}
              {Array.from({ length: table.maxSeats }).map((_, seatIdx) => {
                const visualIdx = (seatIdx - heroRotation + table.maxSeats) % table.maxSeats;
                const pos = getSeatPosition(visualIdx, table.maxSeats);
                const seat = seatByIndex.get(seatIdx);

                if (!seat) {
                  return (
                    <button
                      key={`empty-${seatIdx}`}
                      className="seat-empty"
                      style={pos}
                      disabled={!canJoinNow}
                      title={!table.isSeated && table.mode === 'CASH' && !isBetweenHands ? 'You can only join between hands' : undefined}
                      onClick={() => onJoinSeat(seatIdx)}
                    >
                      <span>{canJoinNow ? '+ Sit' : !table.isSeated && table.mode === 'CASH' ? 'Wait' : `Seat ${seatIdx + 1}`}</span>
                    </button>
                  );
                }

                const isWinner = table.winnerIds.includes(seat.playerId) && table.phase === 'HAND_COMPLETE';
                const isFolded = seat.status === 'FOLDED';
                const isHero = seat.playerId === table.viewerPlayerId;
                const isWaitingNextHand = seat.status === 'SITTING_OUT' && !seat.sitOutNextHand;
                const showdown = showdownByPlayer.get(seat.playerId);
                const seatStats = statsByPlayer.get(seat.playerId);
                const seatHudTooltip = seatStats && seatStats.handsPlayed > 0
                  ? [
                      `${seat.displayName} (${seatStats.handsPlayed}h)`,
                      `BB/100: ${formatSigned(seatStats.bbPer100, 1)} | VPIP: ${formatPercent(seatStats.vpipPercent)} | PFR: ${formatPercent(seatStats.pfrPercent)} | AF: ${formatAf(seatStats.aggressionFactor)}`,
                      `WTSD: ${formatPercent(seatStats.wtsdPercent)} | W$SD: ${formatPercent(seatStats.wsdPercent)} | 3-Bet: ${formatPercent(seatStats.threeBetPercent)} | WWSF: ${formatPercent(seatStats.wwsfPercent)}`,
                      `C-Bet: ${formatPercent(seatStats.cbetFlopPercent)} | F-C-Bet: ${formatPercent(seatStats.foldToCbetFlopPercent)} | F/T/R AFq: ${formatPercent(seatStats.flopAfqPercent)}/${formatPercent(seatStats.turnAfqPercent)}/${formatPercent(seatStats.riverAfqPercent)} | F-Riv: ${formatPercent(seatStats.foldToRiverBetPercent)}`,
                    ].join('\n')
                  : undefined;

                return (
                  <div
                    key={seat.playerId}
                    className={[
                      'seat-pod',
                      seat.isCurrentTurn ? 'active-turn' : '',
                      isWinner ? 'winner' : '',
                      isFolded ? 'folded' : '',
                      isHero ? 'is-hero' : '',
                    ].join(' ')}
                    style={pos}
                  >
                    {seat.isDealer && <span className="pos-badge dealer">D</span>}
                    {seat.isSmallBlind && <span className="pos-badge sb">SB</span>}
                    {seat.isBigBlind && <span className="pos-badge bb">BB</span>}

                    {seat.hasHoleCards && (
                      <div className={`seat-cards ${isHero ? 'hero-cards' : ''}`}>
                        {seat.holeCards.length > 0 ? (
                          seat.holeCards.map((c, ci) => (
                            <PlayingCard
                              key={ci}
                              code={c}
                              size={isHero ? 'md' : 'sm'}
                              fourColor={fourColor}
                              highlighted={winningCardSet.has(c)}
                            />
                          ))
                        ) : (
                          <>
                            <PlayingCard hidden size="sm" />
                            <PlayingCard hidden size="sm" />
                          </>
                        )}
                      </div>
                    )}

                    <div className="seat-plate" title={seatHudTooltip}>
                      <div className="seat-name-row">
                        <span className="seat-name">{seat.displayName}</span>
                        {seat.isBot && <span className="bot-dot" title="AI Bot">AI</span>}
                        {isWaitingNextHand && <span className="next-dot" title="Joins next hand">NEXT</span>}
                        {!seat.isOnline && !seat.isBot && <span className="offline-dot">OFF</span>}
                      </div>
                      <div className="seat-stack">{fmt(seat.stack)}</div>
                      {seatStats && seatStats.handsPlayed > 0 && (
                        <div className="seat-hud-mini">
                          <span>{seatStats.vpipPercent.toFixed(0)}</span>
                          <span className="sep">/</span>
                          <span>{seatStats.pfrPercent.toFixed(0)}</span>
                          <span className="sep">/</span>
                          <span>{seatStats.aggressionFactor.toFixed(1)}</span>
                        </div>
                      )}
                    </div>

                    {seat.lastAction && (
                      <div className={`action-chip act-${seat.lastAction.toLowerCase()}`}>
                        {seat.lastAction}
                        {seat.lastActionAmount > 0 && seat.lastAction !== 'FOLD' && seat.lastAction !== 'CHECK'
                          ? ` ${fmt(seat.lastActionAmount)}`
                          : ''}
                      </div>
                    )}

                    {showdown && (
                      <div className={`showdown-tag ${showdown.totalWon > 0 ? 'win' : ''}`}>
                        {showdown.description}
                        {showdown.totalWon > 0 ? ` (+${fmt(showdown.totalWon)})` : ''}
                      </div>
                    )}

                    {seat.streetContribution > 0 && (
                      <div className="bet-pill">
                        <span className="chip-icon tiny" />
                        {fmt(seat.streetContribution)}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          </div>
        </div>

        {/* Sticky Betting Action Dock (authoritatively driven by server legalActions) */}
        <div className="action-dock">
          {table.isSeated && table.myCurrentHand && (
            <div className="hand-strength-row">
              <div className="hand-strength-badge" role="status" aria-live="polite">
                <span className="hand-strength-label">Current Hand</span>
                <strong className="hand-strength-name">{table.myCurrentHand.description}</strong>
              </div>
            </div>
          )}
          {isMyTurn ? (
            <>
              <div className="dock-buttons">
                <button
                  className="btn btn-fold"
                  disabled={!legal.canFold}
                  onClick={() => onAction('FOLD')}
                >
                  Fold
                </button>
                {legal.canCheck ? (
                  <button className="btn btn-call" onClick={() => onAction('CHECK')}>
                    Check
                  </button>
                ) : (
                  <button
                    className="btn btn-call"
                    disabled={!legal.canCall}
                    onClick={() => onAction('CALL')}
                  >
                    Call {fmt(legal.callAmount)}
                  </button>
                )}

                {(legal.canBet || legal.canRaise) && (
                  <button
                    className="btn btn-raise"
                    onClick={() => onAction(legal.canBet ? 'BET' : 'RAISE', betAmount)}
                  >
                    {legal.canBet ? 'Bet' : 'Raise to'} {fmt(betAmount)}
                  </button>
                )}

                {legal.canAllIn && (
                  <button className="btn btn-allin" onClick={() => onAction('ALL_IN')}>
                    All-In {fmt(legal.allInToTotal)}
                  </button>
                )}
              </div>

              {(legal.canBet || legal.canRaise) && (
                <div className="dock-sizer">
                  <div className="presets">
                    <button type="button" onClick={() => setBetAmount(sliderMin)}>Min</button>
                    <button type="button" onClick={() => applyPreset(0.5)}>½ Pot</button>
                    <button type="button" onClick={() => applyPreset(0.75)}>¾ Pot</button>
                    <button type="button" onClick={() => applyPreset(1.0)}>Pot</button>
                    <button type="button" onClick={() => setBetAmount(sliderMax)}>Max</button>
                  </div>
                  <input
                    type="range"
                    min={sliderMin}
                    max={sliderMax}
                    step={Math.max(1, Math.min(table.smallBlind, sliderMax - sliderMin))}
                    value={Math.max(sliderMin, Math.min(sliderMax, betAmount))}
                    onChange={(e) => setBetAmount(Number(e.target.value))}
                  />
                  <input
                    className="sizer-num"
                    type="number"
                    min={sliderMin}
                    max={sliderMax}
                    value={betAmount}
                    onChange={(e) => setBetAmount(Math.max(sliderMin, Math.min(sliderMax, Number(e.target.value) || sliderMin)))}
                  />
                </div>
              )}
            </>
          ) : (
            <div className="dock-waiting">
              {table.isSeated && heroSeat?.stack === 0 && table.allowRebuy ? (
                <>
                  <span>You are out of chips.</span>
                  <button className="btn btn-primary btn-sm" onClick={() => onRebuy(table.startingStack)}>
                    Rebuy +{fmt(table.startingStack)}
                  </button>
                </>
              ) : (
                <span>
                  {table.phase === 'HAND_COMPLETE'
                    ? !table.isSeated && table.mode === 'CASH' && hasOpenSeat
                      ? 'Hand complete — take an open seat now or click Deal Hand.'
                      : 'Settling pot — next hand dealing shortly...'
                    : table.phase === 'WAITING'
                      ? table.seats.length >= 2
                        ? 'Ready to play — click Deal Hand to start.'
                        : 'Seat at least 2 players to start the game.'
                      : !table.isSeated && table.mode === 'CASH' && hasOpenSeat
                        ? `Spectating — ${seatByIndex.get(table.activeSeat)?.displayName ?? 'player'} to act (join between hands).`
                        : table.activePlayerId
                          ? `Waiting for ${seatByIndex.get(table.activeSeat)?.displayName ?? 'player'}...`
                          : 'Dealing...'}
                </span>
              )}
            </div>
          )}
        </div>

        <PlayerStatsPanel
          stats={playerStatsList}
          seats={table.seats}
          viewerPlayerId={table.viewerPlayerId}
        />
      </div>

      {/* Right Side Drawer */}
      <aside className="side-drawer">
        <div className="drawer-tabs">
          <button className={sideTab === 'log' ? 'active' : ''} onClick={() => setSideTab('log')}>
            Log
          </button>
          <button className={sideTab === 'stats' ? 'active' : ''} onClick={() => setSideTab('stats')}>
            Stats
          </button>
          <button
            className={sideTab === 'history' ? 'active' : ''}
            onClick={() => {
              setSideTab('history');
              onLoadHistory();
            }}
          >
            History
          </button>
          <button className={sideTab === 'controls' ? 'active' : ''} onClick={() => setSideTab('controls')}>
            Controls
          </button>
          {table.tournamentId && (
            <button className={sideTab === 'tournament' ? 'active' : ''} onClick={() => setSideTab('tournament')}>
              Tourney
            </button>
          )}
        </div>

        <div className="drawer-body">
          {sideTab === 'log' && (
            <div className="log-list">
              {[...table.recentLogs].reverse().map((entry) => (
                <div key={entry.id} className={`log-line log-${entry.kind.toLowerCase()}`}>
                  {entry.message}
                </div>
              ))}
            </div>
          )}

          {sideTab === 'stats' && (
            <div className="drawer-stats-list">
              {playerStatsList.length === 0 ? (
                <p className="empty-note">Statistics appear after players join and complete hands.</p>
              ) : (
                playerStatsList.map((row) => {
                  const isHero = row.playerId === table.viewerPlayerId;
                  const seat = table.seats.find((s) => s.playerId === row.playerId);
                  const bbClass = row.bbPer100 > 0 ? 'stat-pos' : row.bbPer100 < 0 ? 'stat-neg' : '';
                  return (
                    <div key={row.playerId} className={`drawer-stat-card ${isHero ? 'hero' : ''}`}>
                      <div className="drawer-stat-head">
                        <span className="hud-player-cell">
                          <strong>{row.displayName}</strong>
                          {isHero && <span className="hud-badge hero">You</span>}
                          {seat?.isBot && <span className="hud-badge bot">AI</span>}
                        </span>
                        <span className={`mono strong ${bbClass}`}>{formatSigned(row.bbPer100, 1)} BB/100</span>
                      </div>
                      <div className="drawer-stat-meta">
                        <span>{row.handsPlayed} hands</span>
                        <span>VPIP {formatPercent(row.vpipPercent)}</span>
                        <span>PFR {formatPercent(row.pfrPercent)}</span>
                        <span>AF {formatAf(row.aggressionFactor)}</span>
                      </div>
                      <div className="drawer-stat-meta">
                        <span>WTSD {formatPercent(row.wtsdPercent)}</span>
                        <span>W$SD {formatPercent(row.wsdPercent)}</span>
                        <span>3-Bet {formatPercent(row.threeBetPercent)}</span>
                        <span>WWSF {formatPercent(row.wwsfPercent)}</span>
                      </div>
                      <div className="drawer-stat-meta">
                        <span>C-Bet {formatPercent(row.cbetFlopPercent)}</span>
                        <span>F-CBet {formatPercent(row.foldToCbetFlopPercent)}</span>
                        <span>AFq {row.flopAfqPercent.toFixed(0)}/{row.turnAfqPercent.toFixed(0)}/{row.riverAfqPercent.toFixed(0)}</span>
                        <span>F-Riv {formatPercent(row.foldToRiverBetPercent)}</span>
                      </div>
                    </div>
                  );
                })
              )}
            </div>
          )}

          {sideTab === 'history' && (
            <div className="history-panel">
              {handReplay ? (
                <div className="replay-box">
                  <div className="replay-head">
                    <strong>Replay Hand #{handReplay.handNumber}</strong>
                    <button className="btn btn-ghost btn-xs" onClick={onCloseReplay}>
                      Back
                    </button>
                  </div>
                  <div className="replay-seed">Seed: {handReplay.seed} • Pot: {fmt(handReplay.totalPot)}</div>
                  <div className="replay-board">
                    {(handReplay.steps[replayStep]?.board ?? []).map((c, i) => (
                      <PlayingCard key={i} code={c} size="sm" fourColor={fourColor} />
                    ))}
                  </div>
                  <div className="replay-current">
                    {handReplay.steps[replayStep]?.label ?? 'Start of hand'}
                  </div>
                  <div className="replay-controls">
                    <button
                      className="btn btn-ghost btn-xs"
                      disabled={replayStep <= 0}
                      onClick={() => setReplayStep((s) => Math.max(0, s - 1))}
                    >
                      Prev
                    </button>
                    <span>
                      {replayStep + 1} / {Math.max(1, handReplay.steps.length)}
                    </span>
                    <button
                      className="btn btn-ghost btn-xs"
                      disabled={replayStep >= handReplay.steps.length - 1}
                      onClick={() => setReplayStep((s) => Math.min(handReplay.steps.length - 1, s + 1))}
                    >
                      Next
                    </button>
                  </div>
                </div>
              ) : handHistory.length === 0 ? (
                <p className="empty-note">Completed hands will appear here with deterministic replay.</p>
              ) : (
                handHistory.map((h) => (
                  <button
                    key={h.handNumber}
                    className="history-item"
                    onClick={() => onLoadReplay(h.handNumber)}
                  >
                    <div className="history-top">
                      <strong>Hand #{h.handNumber}</strong>
                      <span>Pot {fmt(h.totalPot)}</span>
                    </div>
                    <div className="history-win">
                      {h.winnerNames.join(', ')} {h.winningHand ? `• ${h.winningHand}` : ''}
                    </div>
                    {h.communityCards.length > 0 && (
                      <div className="history-board">{h.communityCards.join(' ')}</div>
                    )}
                  </button>
                ))
              )}
            </div>
          )}

          {sideTab === 'controls' && (
            <div className="controls-panel">
              {table.isSeated && heroSeat && (
                <div className="control-group">
                  <h4>Your Seat</h4>
                  {table.allowRebuy && (
                    <button
                      className="btn btn-secondary btn-sm full"
                      onClick={() => onRebuy(table.startingStack)}
                    >
                      Add Chips (+{fmt(table.startingStack)})
                    </button>
                  )}
                  <button
                    className="btn btn-ghost btn-sm full"
                    onClick={() => onSitOut(!heroSeat.sitOutNextHand)}
                  >
                    {heroSeat.sitOutNextHand ? 'Resume Next Hand' : 'Sit Out Next Hand'}
                  </button>
                </div>
              )}

              {table.mode === 'CASH' && (
                <div className="control-group">
                  <h4>AI Bots</h4>
                  <select value={selectedBotType} onChange={(e) => setSelectedBotType(e.target.value)}>
                    <BotSelectOptions bots={botCatalog} />
                  </select>
                  <button
                    className="btn btn-primary btn-sm full"
                    disabled={table.seats.length >= table.maxSeats}
                    onClick={() => onAddBot(selectedBotType)}
                  >
                    + Add Bot to Table
                  </button>
                  {!isBetweenHands && (
                    <span className="control-hint">
                      Hand in progress: added bots join next hand; removed bots auto-fold.
                    </span>
                  )}
                  {table.seats.some((s) => s.isBot) && (
                    <div className="bot-remove-list">
                      {table.seats
                        .filter((s) => s.isBot)
                        .map((b) => (
                          <div key={b.playerId} className="bot-remove-row">
                            <span>{b.displayName}</span>
                            <button className="btn btn-danger-ghost btn-xs" onClick={() => onRemoveBot(b.seatIndex)}>
                              Remove
                            </button>
                          </div>
                        ))}
                    </div>
                  )}
                </div>
              )}

              <div className="control-group">
                <h4>Table Info</h4>
                <div className="kv-row"><span>Mode</span><strong>{table.mode}</strong></div>
                <div className="kv-row"><span>Seats</span><strong>{table.seats.length}/{table.maxSeats}</strong></div>
                <div className="kv-row"><span>Rebuy</span><strong>{table.allowRebuy ? 'Allowed' : 'No'}</strong></div>
              </div>

              {table.mode === 'CASH' && (
                <div className="control-group">
                  <h4>Manage Table</h4>
                  {confirmDeleteTable ? (
                    <div className="confirm-row">
                      <button
                        className="btn btn-danger-ghost btn-sm full"
                        onClick={() => {
                          setConfirmDeleteTable(false);
                          onDeleteTable();
                        }}
                      >
                        Confirm Delete Table
                      </button>
                      <button
                        className="btn btn-ghost btn-sm full"
                        onClick={() => setConfirmDeleteTable(false)}
                      >
                        Cancel
                      </button>
                    </div>
                  ) : (
                    <button
                      className="btn btn-danger-ghost btn-sm full"
                      onClick={() => setConfirmDeleteTable(true)}
                    >
                      Delete Table
                    </button>
                  )}
                </div>
              )}
            </div>
          )}

          {sideTab === 'tournament' && tournament && (
            <div className="tourney-panel">
              <div className="control-group">
                <h4>{tournament.name}</h4>
                <div className="kv-row"><span>Status</span><strong>{tournament.status}</strong></div>
                <div className="kv-row"><span>Remaining</span><strong>{tournament.remainingPlayers}/{tournament.registeredCount}</strong></div>
                <div className="kv-row"><span>Level {tournament.currentLevel}</span><strong>{tournament.activeBlindLevel.smallBlind}/{tournament.activeBlindLevel.bigBlind}</strong></div>
                <div className="kv-row"><span>Prize Pool</span><strong>{fmt(tournament.prizePool)}</strong></div>
              </div>

              {tournament.tableIds.length > 1 && (
                <div className="control-group">
                  <h4>Tables ({tournament.tableIds.length})</h4>
                  <div className="table-switcher">
                    {tournament.tableIds.map((tid, i) => (
                      <button
                        key={tid}
                        className={`btn btn-xs ${tid === table.tableId ? 'btn-primary' : 'btn-ghost'}`}
                        onClick={() => onSwitchTable(tid)}
                      >
                        Table {i + 1}
                      </button>
                    ))}
                  </div>
                </div>
              )}

              <div className="control-group">
                <h4>Standings</h4>
                <div className="standings-list">
                  {tournament.standings.map((row, idx) => (
                    <div key={row.playerId} className={`standing-row ${row.status === 'ELIMINATED' ? 'eliminated' : ''}`}>
                      <span className="st-rank">{row.finishPlace > 0 ? `#${row.finishPlace}` : idx + 1}</span>
                      <span className="st-name">{row.displayName}</span>
                      <span className="st-chips">
                        {row.status === 'ELIMINATED'
                          ? row.prizeChips > 0 ? `🏆 ${fmt(row.prizeChips)}` : 'OUT'
                          : fmt(row.chips)}
                      </span>
                    </div>
                  ))}
                </div>
              </div>
            </div>
          )}
        </div>
      </aside>
    </div>
  );
};
