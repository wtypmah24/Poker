import React, { useMemo, useState } from 'react';
import { HudStats, SeatDto } from '../types';

interface PlayerStatsPanelProps {
  stats: HudStats[];
  seats: SeatDto[];
  viewerPlayerId: string;
}

export function formatSigned(n: number, decimals = 0): string {
  const fixed = decimals > 0 ? n.toFixed(decimals) : n.toLocaleString('en-US');
  return n > 0 ? `+${fixed}` : fixed;
}

export function formatPercent(n: number): string {
  return `${Number.isFinite(n) ? n.toFixed(1) : '0.0'}%`;
}

export function formatAf(n: number): string {
  return Number.isFinite(n) ? n.toFixed(2) : '0.00';
}

export const PlayerStatsPanel: React.FC<PlayerStatsPanelProps> = ({
  stats,
  seats,
  viewerPlayerId,
}) => {
  const [expanded, setExpanded] = useState(true);

  const seatById = useMemo(() => {
    const map = new Map<string, SeatDto>();
    for (const s of seats) {
      map.set(s.playerId, s);
    }
    return map;
  }, [seats]);

  const orderedStats = useMemo(() => {
    const rows = [...stats];
    rows.sort((a, b) => {
      const aHero = a.playerId === viewerPlayerId ? 1 : 0;
      const bHero = b.playerId === viewerPlayerId ? 1 : 0;
      if (aHero !== bHero) return bHero - aHero;
      const aSeated = seatById.has(a.playerId) ? 1 : 0;
      const bSeated = seatById.has(b.playerId) ? 1 : 0;
      if (aSeated !== bSeated) return bSeated - aSeated;
      if (b.handsPlayed !== a.handsPlayed) return b.handsPlayed - a.handsPlayed;
      return b.bbPer100 - a.bbPer100;
    });
    return rows;
  }, [stats, viewerPlayerId, seatById]);

  const maxHands = orderedStats.reduce((acc, s) => Math.max(acc, s.handsPlayed), 0);

  return (
    <section className="hud-panel" aria-label="Player statistics and postflop analytics">
      <button
        type="button"
        className="hud-panel-header"
        onClick={() => setExpanded((v) => !v)}
        aria-expanded={expanded}
      >
        <div className="hud-panel-title">
          <h3>Player Statistics &amp; Postflop HUD</h3>
          <span className="pill pill-emerald">{orderedStats.length} players</span>
          <span className="hud-panel-sub">
            {maxHands > 0 ? `${maxHands} hands tracked` : 'Stats populate after the first completed hand'}
          </span>
        </div>
        <span className="hud-chevron">{expanded ? '▾' : '▸'}</span>
      </button>

      {expanded && (
        <div className="hud-panel-body">
          {orderedStats.length === 0 ? (
            <p className="empty-note">Seat players and play hands to populate live statistics.</p>
          ) : (
            <>
              <div className="hud-section">
                <div className="hud-section-head">
                  <h4>Player Statistics</h4>
                  <span className="hud-section-meta">BB/100 · VPIP · PFR · AF · WTSD · W$SD</span>
                </div>
                <div className="hud-table-wrap">
                  <table className="hud-table">
                    <thead>
                      <tr>
                        <th>Player</th>
                        <th>Hands</th>
                        <th>BB/100</th>
                        <th>VPIP</th>
                        <th>PFR</th>
                        <th>AF</th>
                        <th>WTSD</th>
                        <th>W$SD</th>
                      </tr>
                    </thead>
                    <tbody>
                      {orderedStats.map((row) => {
                        const seat = seatById.get(row.playerId);
                        const isHero = row.playerId === viewerPlayerId;
                        const bbClass = row.bbPer100 > 0 ? 'stat-pos' : row.bbPer100 < 0 ? 'stat-neg' : '';
                        return (
                          <tr key={row.playerId} className={isHero ? 'hud-row-hero' : ''}>
                            <td>
                              <span className="hud-player-cell">
                                <strong>{row.displayName}</strong>
                                {isHero && <span className="hud-badge hero">You</span>}
                                {seat?.isBot && <span className="hud-badge bot">AI</span>}
                                {!seat && <span className="hud-badge left">Left</span>}
                              </span>
                            </td>
                            <td className="mono">{row.handsPlayed}</td>
                            <td className={`mono strong ${bbClass}`}>{formatSigned(row.bbPer100, 1)}</td>
                            <td className="mono">{formatPercent(row.vpipPercent)}</td>
                            <td className="mono">{formatPercent(row.pfrPercent)}</td>
                            <td className="mono">{formatAf(row.aggressionFactor)}</td>
                            <td className="mono">{formatPercent(row.wtsdPercent)}</td>
                            <td className="mono">{formatPercent(row.wsdPercent)}</td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </div>

              <div className="hud-section">
                <div className="hud-section-head">
                  <h4>Postflop HUD &amp; Street-by-Street Analytics</h4>
                  <span className="hud-section-meta">3-Bet · WWSF · C-Bet · Street AFq · Fold to River</span>
                </div>
                <div className="hud-table-wrap">
                  <table className="hud-table">
                    <thead>
                      <tr>
                        <th>Player</th>
                        <th>3-Bet %</th>
                        <th>WWSF %</th>
                        <th>Flop C-Bet %</th>
                        <th>Fold to C-Bet %</th>
                        <th>Flop AFq</th>
                        <th>Turn AFq</th>
                        <th>River AFq</th>
                        <th>Fold to River %</th>
                      </tr>
                    </thead>
                    <tbody>
                      {orderedStats.map((row) => {
                        const seat = seatById.get(row.playerId);
                        const isHero = row.playerId === viewerPlayerId;
                        return (
                          <tr key={row.playerId} className={isHero ? 'hud-row-hero' : ''}>
                            <td>
                              <span className="hud-player-cell">
                                <strong>{row.displayName}</strong>
                                {isHero && <span className="hud-badge hero">You</span>}
                                {seat?.isBot && <span className="hud-badge bot">AI</span>}
                                {!seat && <span className="hud-badge left">Left</span>}
                              </span>
                            </td>
                            <td className="mono">{formatPercent(row.threeBetPercent)}</td>
                            <td className="mono strong">{formatPercent(row.wwsfPercent)}</td>
                            <td className="mono">{formatPercent(row.cbetFlopPercent)}</td>
                            <td className="mono">{formatPercent(row.foldToCbetFlopPercent)}</td>
                            <td><span className="hud-afq-pill">{formatPercent(row.flopAfqPercent)}</span></td>
                            <td><span className="hud-afq-pill">{formatPercent(row.turnAfqPercent)}</span></td>
                            <td><span className="hud-afq-pill">{formatPercent(row.riverAfqPercent)}</span></td>
                            <td className="mono">{formatPercent(row.foldToRiverBetPercent)}</td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </div>
            </>
          )}
        </div>
      )}
    </section>
  );
};
