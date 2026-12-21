import React, { useState } from 'react';
import { LobbySnapshot, TournamentSummary } from '../types';

interface LobbyViewProps {
    lobby: LobbySnapshot | null;
    playerId?: string;
    onJoinTable: (tableId: string) => void;
    onWatchTable: (tableId: string) => void;
    onCreateTable: (params: Record<string, unknown>) => void;
    onCreateTournament: (params: Record<string, unknown>) => void;
    onJoinTournament: (tournamentId: string) => void;
    onFillTournamentBots: (tournamentId: string, count: number) => void;
    onStartTournament: (tournamentId: string) => void;
    onOpenTournamentTable: (tournament: TournamentSummary, tableId: string) => void;
}

type LobbyTab = 'cash' | 'tournaments' | 'arena';

function fmtChips(n: number): string {
    return n.toLocaleString('en-US');
}

export const LobbyView: React.FC<LobbyViewProps> = ({
                                                        lobby,
                                                        playerId,
                                                        onJoinTable,
                                                        onWatchTable,
                                                        onCreateTable,
                                                        onCreateTournament,
                                                        onJoinTournament,
                                                        onFillTournamentBots,
                                                        onStartTournament,
                                                        onOpenTournamentTable,
                                                    }) => {
    const [tab, setTab] = useState<LobbyTab>('cash');
    const [showCreateTable, setShowCreateTable] = useState(false);
    const [showCreateTournament, setShowCreateTournament] = useState(false);

    // Create table form state
    const [tName, setTName] = useState("Friday Night Hold'em");
    const [tSb, setTSb] = useState(10);
    const [tBb, setTBb] = useState(20);
    const [tStack, setTStack] = useState(2000);
    const [tSeats, setTSeats] = useState(6);
    const [tBots, setTBots] = useState(3);
    const [tBotType, setTBotType] = useState('MIXED');
    const [tAutoJoin, setTAutoJoin] = useState(true);

    // Create tournament form state
    const [trnName, setTrnName] = useState('Turbo Cup');
    const [trnType, setTrnType] = useState<'SNG' | 'MTT'>('SNG');
    const [trnMaxPlayers, setTrnMaxPlayers] = useState(6);
    const [trnPerTable, setTrnPerTable] = useState(6);
    const [trnStack, setTrnStack] = useState(1500);
    const [trnSpeed, setTrnSpeed] = useState('TURBO');
    const [trnBots, setTrnBots] = useState(4);
    const [trnBotType, setTrnBotType] = useState('MIXED');

    const cashTables = lobby?.cashTables ?? [];
    const tournaments = lobby?.tournaments ?? [];
    const runningHands = cashTables.filter((t) => t.phase !== 'WAITING' && t.phase !== 'HAND_COMPLETE').length;
    const totalBots = cashTables.reduce((acc, t) => acc + t.botCount, 0);

    const renderBotOptions = () => (
        <>
            <option value="MIXED">Mixed Styles</option>
            {lobby?.bots && lobby.bots.length > 0 ? (
                lobby.bots.map((b) => (
                    <option key={b.type} value={b.type}>
                        {b.label}
                    </option>
                ))
            ) : (
                <>
                    <option value="BALANCED">Balanced</option>
                    <option value="TAG">Tight-Aggressive (TAG)</option>
                    <option value="LAG">Loose-Aggressive (LAG)</option>
                    <option value="RANDOM">Random Baseline</option>
                    <option value="NEURAL">Neural Bot (RL)</option>
                </>
            )}
        </>
    );

    const submitCreateTable = (e: React.FormEvent) => {
        e.preventDefault();
        onCreateTable({
            name: tName.trim() || 'Custom Table',
            smallBlind: tSb,
            bigBlind: Math.max(tBb, tSb),
            startingStack: tStack,
            maxSeats: tSeats,
            botCount: tBots,
            botType: tBotType,
            autoStart: true,
            autoJoin: tAutoJoin,
        });
        setShowCreateTable(false);
    };

    const submitCreateTournament = (e: React.FormEvent) => {
        e.preventDefault();
        onCreateTournament({
            name: trnName.trim() || 'Poker Tournament',
            type: trnType,
            maxPlayers: trnMaxPlayers,
            playersPerTable: trnPerTable,
            startingStack: trnStack,
            blindSpeed: trnSpeed,
            botFillCount: trnBots,
            botType: trnBotType,
        });
        setShowCreateTournament(false);
        setTab('tournaments');
    };

    return (
        <main className="lobby-shell">
            <section className="lobby-hero">
                <div>
                    <span className="eyebrow">No-Limit Texas Hold&apos;em • Virtual Chips Only</span>
                    <h1>Play sharp poker. Test AI strategies.</h1>
                    <p className="hero-sub">
                        Real-time multiplayer tables, Sit &amp; Go and Multi-Table Tournaments powered by a pure, deterministic Java poker engine.
                    </p>
                </div>
                <div className="hero-actions">
                    <button className="btn btn-primary" onClick={() => setShowCreateTable(true)}>
                        + New Cash Table
                    </button>
                    <button className="btn btn-secondary" onClick={() => setShowCreateTournament(true)}>
                        + New Tournament
                    </button>
                </div>
            </section>

            <section className="stats-strip">
                <div className="stat-card">
                    <span className="stat-label">Cash Tables</span>
                    <strong className="stat-value">{cashTables.length}</strong>
                </div>
                <div className="stat-card">
                    <span className="stat-label">Active Hands</span>
                    <strong className="stat-value">{runningHands}</strong>
                </div>
                <div className="stat-card">
                    <span className="stat-label">Tournaments</span>
                    <strong className="stat-value">{tournaments.length}</strong>
                </div>
                <div className="stat-card">
                    <span className="stat-label">Online / AI Bots</span>
                    <strong className="stat-value">
                        {lobby?.onlinePlayers ?? 0} <span className="muted">/ {totalBots}</span>
                    </strong>
                </div>
            </section>

            <div className="tabs-bar">
                <button className={`tab-btn ${tab === 'cash' ? 'active' : ''}`} onClick={() => setTab('cash')}>
                    Cash Games <span className="tab-count">{cashTables.length}</span>
                </button>
                <button className={`tab-btn ${tab === 'tournaments' ? 'active' : ''}`} onClick={() => setTab('tournaments')}>
                    Tournaments (SNG &amp; MTT) <span className="tab-count">{tournaments.length}</span>
                </button>
                <button className={`tab-btn ${tab === 'arena' ? 'active' : ''}`} onClick={() => setTab('arena')}>
                    AI Arena Foundation
                </button>
            </div>

            {tab === 'cash' && (
                <div className="card-grid">
                    {cashTables.map((t) => {
                        const isFull = t.occupiedSeats >= t.maxSeats;
                        return (
                            <article key={t.tableId} className="lobby-card">
                                <div className="lobby-card-head">
                                    <div>
                                        <span className="pill pill-emerald">NLH Cash</span>
                                        <h3>{t.name}</h3>
                                    </div>
                                    <span className={`phase-badge ${t.phase === 'WAITING' ? 'waiting' : 'live'}`}>
                    {t.phase === 'WAITING' ? 'OPEN' : t.phase.replace('_', ' ')}
                  </span>
                                </div>

                                <div className="meta-grid">
                                    <div>
                                        <span className="meta-label">Blinds</span>
                                        <span className="meta-value">
                      {t.smallBlind}/{t.bigBlind}
                    </span>
                                    </div>
                                    <div>
                                        <span className="meta-label">Buy-in</span>
                                        <span className="meta-value">{fmtChips(t.startingStack)}</span>
                                    </div>
                                    <div>
                                        <span className="meta-label">Seats</span>
                                        <span className="meta-value">
                      {t.occupiedSeats}/{t.maxSeats}
                    </span>
                                    </div>
                                    <div>
                                        <span className="meta-label">AI Bots</span>
                                        <span className="meta-value">{t.botCount}</span>
                                    </div>
                                </div>

                                <div className="seat-dots">
                                    {Array.from({ length: t.maxSeats }).map((_, idx) => (
                                        <span
                                            key={idx}
                                            className={`seat-dot ${idx < t.occupiedSeats ? (idx < t.botCount ? 'bot' : 'human') : ''}`}
                                        />
                                    ))}
                                    {t.handNumber > 0 && <span className="hand-tag">Hand #{t.handNumber}</span>}
                                </div>

                                <div className="lobby-card-actions">
                                    <button
                                        className="btn btn-primary btn-sm"
                                        disabled={isFull}
                                        onClick={() => onJoinTable(t.tableId)}
                                    >
                                        {isFull ? 'Table Full' : 'Take Seat'}
                                    </button>
                                    <button className="btn btn-ghost btn-sm" onClick={() => onWatchTable(t.tableId)}>
                                        Spectate
                                    </button>
                                </div>
                            </article>
                        );
                    })}
                </div>
            )}

            {tab === 'tournaments' && (
                <div className="card-grid">
                    {tournaments.map((trn) => {
                        const isRegistered = Boolean(playerId && trn.registeredPlayerIds.includes(playerId));
                        const openSlots = trn.maxPlayers - trn.registeredCount;
                        return (
                            <article key={trn.tournamentId} className="lobby-card">
                                <div className="lobby-card-head">
                                    <div>
                    <span className={`pill ${trn.type === 'MTT' ? 'pill-gold' : 'pill-blue'}`}>
                      {trn.type === 'MTT' ? 'Multi-Table' : 'Sit & Go'}
                    </span>
                                        <h3>{trn.name}</h3>
                                    </div>
                                    <span className={`phase-badge ${trn.status === 'RUNNING' ? 'live' : trn.status === 'COMPLETED' ? 'done' : 'waiting'}`}>
                    {trn.status}
                  </span>
                                </div>

                                <div className="meta-grid">
                                    <div>
                                        <span className="meta-label">Players</span>
                                        <span className="meta-value">
                      {trn.status === 'REGISTERING'
                          ? `${trn.registeredCount}/${trn.maxPlayers}`
                          : `${trn.remainingPlayers}/${trn.registeredCount}`}
                    </span>
                                    </div>
                                    <div>
                                        <span className="meta-label">Stack</span>
                                        <span className="meta-value">{fmtChips(trn.startingStack)}</span>
                                    </div>
                                    <div>
                                        <span className="meta-label">Blinds (L{trn.currentLevel})</span>
                                        <span className="meta-value">
                      {trn.activeBlindLevel.smallBlind}/{trn.activeBlindLevel.bigBlind}
                                            {trn.activeBlindLevel.ante > 0 ? ` +${trn.activeBlindLevel.ante}` : ''}
                    </span>
                                    </div>
                                    <div>
                                        <span className="meta-label">Speed</span>
                                        <span className="meta-value">{trn.blindSpeed}</span>
                                    </div>
                                </div>

                                {trn.status === 'COMPLETED' && trn.standings[0] && (
                                    <div className="champ-banner">
                                        🏆 Champion: <strong>{trn.standings[0].displayName}</strong> ({fmtChips(trn.standings[0].prizeChips)} chips)
                                    </div>
                                )}

                                {trn.payouts.length > 0 && (
                                    <div className="payout-strip">
                                        {trn.payouts.slice(0, 3).map((p) => (
                                            <span key={p.place} className="payout-chip">
                        #{p.place}: {Math.round(p.percentage)}%
                      </span>
                                        ))}
                                    </div>
                                )}

                                <div className="lobby-card-actions wrap">
                                    {trn.status === 'REGISTERING' && (
                                        <>
                                            <button
                                                className="btn btn-primary btn-sm"
                                                disabled={isRegistered || openSlots <= 0}
                                                onClick={() => onJoinTournament(trn.tournamentId)}
                                            >
                                                {isRegistered ? 'Registered' : 'Register'}
                                            </button>
                                            {openSlots > 0 && (
                                                <button
                                                    className="btn btn-secondary btn-sm"
                                                    onClick={() => onFillTournamentBots(trn.tournamentId, openSlots)}
                                                >
                                                    Fill {openSlots} Bots
                                                </button>
                                            )}
                                            <button className="btn btn-ghost btn-sm" onClick={() => onStartTournament(trn.tournamentId)}>
                                                Start Now
                                            </button>
                                        </>
                                    )}
                                    {trn.status === 'RUNNING' &&
                                        trn.tableIds.map((tid, i) => (
                                            <button
                                                key={tid}
                                                className="btn btn-primary btn-sm"
                                                onClick={() => onOpenTournamentTable(trn, tid)}
                                            >
                                                Watch Table {i + 1}
                                            </button>
                                        ))}
                                </div>
                            </article>
                        );
                    })}
                </div>
            )}

            {tab === 'arena' && (
                <section className="arena-panel">
                    <div className="arena-info">
                        <span className="pill pill-gold">Architecture Ready</span>
                        <h2>Headless AI Bot Arena</h2>
                        <p>
                            The <code>poker-engine</code> and <code>poker-bots</code> Maven modules have zero Spring, HTTP, or WebSocket dependencies.
                            You can run thousands of deterministic bot-vs-bot hands per second directly from Java using <code>ArenaRunner</code>.
                        </p>
                        <div className="bot-catalog">
                            {(lobby?.bots ?? []).map((bot) => (
                                <div key={bot.type} className="bot-card">
                                    <div className="bot-card-top">
                                        <strong>{bot.label}</strong>
                                        <span className="pill pill-emerald">{bot.style}</span>
                                    </div>
                                    <p>{bot.description}</p>
                                </div>
                            ))}
                        </div>
                    </div>
                    <div className="arena-cta">
                        <h3>Live Bot-vs-Bot Showcase</h3>
                        <p>Watch built-in bots battle in real time with hidden information strictly enforced. Spectate any table, click Deal Hand when 2+ players are seated, or take an open seat between hands.</p>
                        {(() => {
                            const demo =
                                cashTables.find((t) => t.name.includes('Arena')) ??
                                cashTables.find((t) => t.botCount >= 2) ??
                                cashTables[0];
                            return (
                                <button
                                    className="btn btn-primary"
                                    disabled={!demo}
                                    onClick={() => demo && onWatchTable(demo.tableId)}
                                >
                                    Spectate Live Bots →
                                </button>
                            );
                        })()}
                    </div>
                </section>
            )}

            {showCreateTable && (
                <div className="modal-backdrop" onClick={() => setShowCreateTable(false)}>
                    <form className="modal-card" onClick={(e) => e.stopPropagation()} onSubmit={submitCreateTable}>
                        <h2>Create Cash Table</h2>
                        <label>
                            Table Name
                            <input value={tName} onChange={(e) => setTName(e.target.value)} maxLength={32} required />
                        </label>
                        <div className="form-row">
                            <label>
                                Small Blind
                                <input type="number" min={1} value={tSb} onChange={(e) => setTSb(Number(e.target.value))} />
                            </label>
                            <label>
                                Big Blind
                                <input type="number" min={1} value={tBb} onChange={(e) => setTBb(Number(e.target.value))} />
                            </label>
                        </div>
                        <div className="form-row">
                            <label>
                                Starting Stack
                                <input type="number" min={100} step={100} value={tStack} onChange={(e) => setTStack(Number(e.target.value))} />
                            </label>
                            <label>
                                Max Seats
                                <select value={tSeats} onChange={(e) => setTSeats(Number(e.target.value))}>
                                    <option value={2}>2 (Heads-Up)</option>
                                    <option value={4}>4-max</option>
                                    <option value={6}>6-max</option>
                                    <option value={9}>9-max (Full Ring)</option>
                                </select>
                            </label>
                        </div>
                        <div className="form-row">
                            <label>
                                Starting AI Bots
                                <input type="number" min={0} max={tSeats} value={tBots} onChange={(e) => setTBots(Number(e.target.value))} />
                            </label>
                            <label>
                                Bot Style
                                <select value={tBotType} onChange={(e) => setTBotType(e.target.value)}>
                                    {renderBotOptions()}
                                </select>
                            </label>
                        </div>
                        <label className="checkbox-row">
                            <input type="checkbox" checked={tAutoJoin} onChange={(e) => setTAutoJoin(e.target.checked)} />
                            <span>Automatically take a seat after creating</span>
                        </label>
                        <div className="modal-actions">
                            <button type="button" className="btn btn-ghost" onClick={() => setShowCreateTable(false)}>
                                Cancel
                            </button>
                            <button type="submit" className="btn btn-primary">
                                Create Table
                            </button>
                        </div>
                    </form>
                </div>
            )}

            {showCreateTournament && (
                <div className="modal-backdrop" onClick={() => setShowCreateTournament(false)}>
                    <form className="modal-card" onClick={(e) => e.stopPropagation()} onSubmit={submitCreateTournament}>
                        <h2>Create Tournament</h2>
                        <label>
                            Tournament Name
                            <input value={trnName} onChange={(e) => setTrnName(e.target.value)} maxLength={32} required />
                        </label>
                        <div className="form-row">
                            <label>
                                Format
                                <select
                                    value={trnType}
                                    onChange={(e) => {
                                        const next = e.target.value as 'SNG' | 'MTT';
                                        setTrnType(next);
                                        setTrnMaxPlayers(next === 'MTT' ? 12 : 6);
                                    }}
                                >
                                    <option value="SNG">Sit &amp; Go (Single Table)</option>
                                    <option value="MTT">Multi-Table Tournament (MTT)</option>
                                </select>
                            </label>
                            <label>
                                Blind Speed
                                <select value={trnSpeed} onChange={(e) => setTrnSpeed(e.target.value)}>
                                    <option value="HYPER">Hyper-Turbo (30s levels)</option>
                                    <option value="TURBO">Turbo (60s levels)</option>
                                    <option value="REGULAR">Regular (3m levels)</option>
                                </select>
                            </label>
                        </div>
                        <div className="form-row">
                            <label>
                                Max Players
                                <input
                                    type="number"
                                    min={2}
                                    max={trnType === 'SNG' ? 9 : 36}
                                    value={trnMaxPlayers}
                                    onChange={(e) => setTrnMaxPlayers(Number(e.target.value))}
                                />
                            </label>
                            <label>
                                Players / Table
                                <select value={trnPerTable} onChange={(e) => setTrnPerTable(Number(e.target.value))}>
                                    <option value={2}>2</option>
                                    <option value={4}>4</option>
                                    <option value={6}>6</option>
                                    <option value={9}>9</option>
                                </select>
                            </label>
                        </div>
                        <div className="form-row">
                            <label>
                                Starting Stack
                                <input type="number" min={500} step={250} value={trnStack} onChange={(e) => setTrnStack(Number(e.target.value))} />
                            </label>
                            <label>
                                Pre-fill AI Bots
                                <input
                                    type="number"
                                    min={0}
                                    max={trnMaxPlayers}
                                    value={trnBots}
                                    onChange={(e) => setTrnBots(Number(e.target.value))}
                                />
                            </label>
                        </div>
                        <label>
                            Bot Style
                            <select value={trnBotType} onChange={(e) => setTrnBotType(e.target.value)}>
                                {renderBotOptions()}
                            </select>
                        </label>
                        <div className="modal-actions">
                            <button type="button" className="btn btn-ghost" onClick={() => setShowCreateTournament(false)}>
                                Cancel
                            </button>
                            <button type="submit" className="btn btn-primary">
                                Create Tournament
                            </button>
                        </div>
                    </form>
                </div>
            )}
        </main>
    );
};