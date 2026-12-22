import React, { useState } from 'react';
import { LobbyView } from './components/LobbyView';
import { PokerTableView } from './components/PokerTableView';
import { sfx } from './sound';
import { usePokerClient } from './usePokerClient';

export const App: React.FC = () => {
  const client = usePokerClient();
  const [fourColor, setFourColor] = useState(true);
  const [soundOn, setSoundOn] = useState(true);
  const [editingName, setEditingName] = useState(false);
  const [nameDraft, setNameDraft] = useState('');

  const toggleSound = () => {
    const next = !soundOn;
    sfx.enabled = next;
    setSoundOn(next);
  };

  const startEditName = () => {
    setNameDraft(client.identity?.displayName ?? '');
    setEditingName(true);
  };

  const saveName = (e: React.FormEvent) => {
    e.preventDefault();
    if (nameDraft.trim()) {
      client.updateName(nameDraft);
    }
    setEditingName(false);
  };

  const connLabel =
    client.status === 'connected'
      ? 'Live'
      : client.status === 'reconnecting'
        ? 'Reconnecting...'
        : client.status === 'connecting'
          ? 'Connecting...'
          : 'Offline';

  return (
    <div className="app-root">
      <header className="app-header">
        <button className="brand-btn" onClick={() => client.closeTableView()}>
          <span className="brand-spade">♠</span>
          <span className="brand-title">
            Hold&apos;em <em>Studio</em>
          </span>
        </button>

        <div className="header-controls">
          {client.identity && (
            editingName ? (
              <form className="name-form" onSubmit={saveName}>
                <input
                  value={nameDraft}
                  onChange={(e) => setNameDraft(e.target.value)}
                  maxLength={24}
                  autoFocus
                  onBlur={saveName}
                />
              </form>
            ) : (
              <button className="profile-chip" onClick={startEditName} title="Click to change nickname">
                <span className="avatar-dot">{client.identity.displayName[0]?.toUpperCase() ?? 'P'}</span>
                <span>{client.identity.displayName}</span>
              </button>
            )
          )}

          <button
            className={`icon-toggle ${fourColor ? 'active' : ''}`}
            onClick={() => setFourColor((v) => !v)}
            title="Toggle 4-color deck"
          >
            4C
          </button>

          <button
            className={`icon-toggle ${soundOn ? 'active' : ''}`}
            onClick={toggleSound}
            title="Toggle sound effects"
          >
            {soundOn ? '♪' : '♪̸'}
          </button>

          <span className={`conn-pill conn-${client.status}`}>
            <span className="conn-dot" />
            {connLabel}
          </span>
        </div>
      </header>

      {client.toast && (
        <div className={`toast toast-${client.toast.kind}`} role="status">
          {client.toast.text}
        </div>
      )}

      {client.activeTable ? (
        <PokerTableView
          table={client.activeTable}
          tournament={
            client.activeTable.tournamentId
              ? client.lobby?.tournaments.find((t) => t.tournamentId === client.activeTable?.tournamentId) ?? client.activeTournament
              : null
          }
          handHistory={client.handHistory}
          handReplay={client.handReplay}
          botCatalog={client.lobby?.bots ?? []}
          fourColor={fourColor}
          onAction={(action, amount) => client.act(client.activeTable!.tableId, action, amount)}
          onBackToLobby={client.closeTableView}
          onLeaveSeat={() => client.leaveSeat(client.activeTable!.tableId)}
          onDeleteTable={() => client.deleteTable(client.activeTable!.tableId)}
          onJoinSeat={(seatIndex) => client.openTable(client.activeTable!.tableId, true, seatIndex)}
          onRebuy={(amount) => client.send('REBUY', { tableId: client.activeTable!.tableId, amount })}
          onSitOut={(sitOut) => client.send('SIT_OUT', { tableId: client.activeTable!.tableId, sitOut })}
          onAddBot={(botType, seatIndex) => client.send('ADD_BOT', { tableId: client.activeTable!.tableId, botType, seatIndex })}
          onRemoveBot={(seatIndex) => client.send('REMOVE_BOT', { tableId: client.activeTable!.tableId, seatIndex })}
          onStartHand={() => client.send('START_HAND', { tableId: client.activeTable!.tableId })}
          onLoadHistory={() => client.send('GET_HAND_HISTORY', { tableId: client.activeTable!.tableId, limit: 25 })}
          onLoadReplay={(handNumber) => client.send('GET_HAND_REPLAY', { tableId: client.activeTable!.tableId, handNumber })}
          onCloseReplay={() => client.setHandReplay(null)}
          onSwitchTable={(tableId) => client.openTable(tableId, false)}
        />
      ) : (
        <LobbyView
          lobby={client.lobby}
          playerId={client.identity?.playerId}
          onJoinTable={(tableId) => client.openTable(tableId, true)}
          onWatchTable={(tableId) => client.openTable(tableId, false)}
          onDeleteTable={(tableId) => client.deleteTable(tableId)}
          onCreateTable={(params) => client.send('CREATE_TABLE', params)}
          onCreateTournament={(params) => client.send('CREATE_TOURNAMENT', params)}
          onJoinTournament={(tournamentId) => client.send('JOIN_TOURNAMENT', { tournamentId })}
          onFillTournamentBots={(tournamentId, count) => client.send('FILL_TOURNAMENT_BOTS', { tournamentId, count, botType: 'MIXED' })}
          onStartTournament={(tournamentId) => client.send('START_TOURNAMENT', { tournamentId })}
          onOpenTournamentTable={(tournament, tableId) => {
            client.setActiveTournament(tournament);
            client.openTable(tableId, false);
          }}
        />
      )}
    </div>
  );
};

export default App;
