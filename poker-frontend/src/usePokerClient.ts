import { useCallback, useEffect, useRef, useState } from 'react';
import {
  ConnectedPayload,
  ConnectionStatus,
  HandReplayDto,
  HandSummary,
  LobbySnapshot,
  TableDeletedPayload,
  TableViewDto,
  TournamentSummary,
  WsEnvelope,
} from './types';
import { sfx } from './sound';

const STORAGE_KEY = 'holdem_studio_session_v1';

interface StoredSession {
  playerId?: string;
  sessionToken?: string;
  displayName?: string;
}

function loadSession(): StoredSession {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    return raw ? (JSON.parse(raw) as StoredSession) : {};
  } catch {
    return {};
  }
}

function saveSession(session: StoredSession): void {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(session));
  } catch {
    // Ignore storage quota errors
  }
}

export function usePokerClient() {
  const [status, setStatus] = useState<ConnectionStatus>('connecting');
  const [identity, setIdentity] = useState<ConnectedPayload | null>(null);
  const [lobby, setLobby] = useState<LobbySnapshot | null>(null);
  const [activeTable, setActiveTable] = useState<TableViewDto | null>(null);
  const [activeTournament, setActiveTournament] = useState<TournamentSummary | null>(null);
  const [handHistory, setHandHistory] = useState<HandSummary[]>([]);
  const [handReplay, setHandReplay] = useState<HandReplayDto | null>(null);
  const [toast, setToast] = useState<{ kind: 'error' | 'info'; text: string } | null>(null);

  const wsRef = useRef<WebSocket | null>(null);
  const reconnectTimerRef = useRef<number | null>(null);
  const pingTimerRef = useRef<number | null>(null);
  const retryCountRef = useRef(0);
  const prevTurnRef = useRef(false);
  const prevPhaseRef = useRef<string | null>(null);
  const prevHandRef = useRef<number>(0);
  const activeTableIdRef = useRef<string | null>(null);

  const showToast = useCallback((kind: 'error' | 'info', text: string) => {
    setToast({ kind, text });
    window.setTimeout(() => {
      setToast((curr) => (curr?.text === text ? null : curr));
    }, 3600);
  }, []);

  const send = useCallback((type: string, payload?: Record<string, unknown>) => {
    const ws = wsRef.current;
    if (!ws || ws.readyState !== WebSocket.OPEN) {
      return false;
    }
    const envelope: WsEnvelope = {
      type,
      requestId: `req-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      payload: payload ?? {},
    };
    ws.send(JSON.stringify(envelope));
    return true;
  }, []);

  const connect = useCallback(() => {
    if (wsRef.current && (wsRef.current.readyState === WebSocket.OPEN || wsRef.current.readyState === WebSocket.CONNECTING)) {
      return;
    }
    const wsUrl = new URL('poker/ws', document.baseURI);
    wsUrl.protocol = wsUrl.protocol === 'https:' ? 'wss:' : 'ws:';
    const url = wsUrl.toString();

    setStatus(retryCountRef.current > 0 ? 'reconnecting' : 'connecting');
    const ws = new WebSocket(url);
    wsRef.current = ws;

    ws.onopen = () => {
      retryCountRef.current = 0;
      setStatus('connected');
      const stored = loadSession();
      ws.send(
        JSON.stringify({
          type: 'CONNECT',
          payload: {
            playerId: stored.playerId,
            sessionToken: stored.sessionToken,
            displayName: stored.displayName,
          },
        }),
      );
      if (pingTimerRef.current) window.clearInterval(pingTimerRef.current);
      pingTimerRef.current = window.setInterval(() => {
        if (ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: 'PING' }));
        }
      }, 20000);
    };

    ws.onmessage = (event) => {
      try {
        const msg = JSON.parse(event.data as string) as WsEnvelope<unknown>;
        switch (msg.type) {
          case 'CONNECTED': {
            const p = msg.payload as ConnectedPayload;
            setIdentity(p);
            saveSession({
              playerId: p.playerId,
              sessionToken: p.sessionToken,
              displayName: p.displayName,
            });
            if (activeTableIdRef.current) {
              ws.send(JSON.stringify({ type: 'WATCH_TABLE', payload: { tableId: activeTableIdRef.current } }));
            }
            break;
          }
          case 'LOBBY_UPDATE': {
            const snap = msg.payload as LobbySnapshot;
            setLobby(snap);
            setActiveTournament((prev) =>
              prev ? snap.tournaments.find((t) => t.tournamentId === prev.tournamentId) ?? prev : null,
            );
            break;
          }
          case 'TABLE_STATE': {
            const view = msg.payload as TableViewDto;
            // Subtle sound effects on transitions
            const isNowMyTurn = Boolean(view.viewerPlayerId && view.activePlayerId === view.viewerPlayerId && view.phase !== 'HAND_COMPLETE');
            if (isNowMyTurn && !prevTurnRef.current) {
              sfx.turnAlert();
            } else if (view.phase !== prevPhaseRef.current) {
              if (view.phase === 'HAND_COMPLETE' && prevPhaseRef.current && prevPhaseRef.current !== 'WAITING') {
                sfx.win();
              } else if (['FLOP', 'TURN', 'RIVER', 'PRE_FLOP'].includes(view.phase)) {
                sfx.card();
              }
            }
            prevTurnRef.current = isNowMyTurn;
            prevPhaseRef.current = view.phase;

            // Refresh hand history automatically when a new hand completes
            if (view.phase === 'HAND_COMPLETE' && view.handNumber !== prevHandRef.current) {
              prevHandRef.current = view.handNumber;
              ws.send(JSON.stringify({ type: 'GET_HAND_HISTORY', payload: { tableId: view.tableId, limit: 25 } }));
            }

            activeTableIdRef.current = view.tableId;
            setActiveTable(view);
            break;
          }
          case 'TOURNAMENT_UPDATE': {
            const t = msg.payload as TournamentSummary;
            setActiveTournament((prev) => (!prev || prev.tournamentId === t.tournamentId ? t : prev));
            break;
          }
          case 'HAND_HISTORY': {
            setHandHistory(msg.payload as HandSummary[]);
            break;
          }
          case 'HAND_REPLAY': {
            setHandReplay(msg.payload as HandReplayDto);
            break;
          }
          case 'TABLE_DELETED': {
            const p = msg.payload as TableDeletedPayload;
            if (activeTableIdRef.current === p.tableId) {
              activeTableIdRef.current = null;
              setActiveTable(null);
              setHandReplay(null);
              setHandHistory([]);
              showToast('info', `Table "${p.name}" was deleted`);
            }
            break;
          }
          case 'ERROR': {
            const err = msg.payload as { code: string; message: string };
            showToast('error', err.message || err.code);
            break;
          }
          default:
            break;
        }
      } catch {
        // Ignore malformed frame
      }
    };

    ws.onclose = () => {
      if (pingTimerRef.current) {
        window.clearInterval(pingTimerRef.current);
        pingTimerRef.current = null;
      }
      wsRef.current = null;
      setStatus('reconnecting');
      const delay = Math.min(8000, 900 * Math.pow(1.4, retryCountRef.current));
      retryCountRef.current += 1;
      reconnectTimerRef.current = window.setTimeout(connect, delay);
    };

    ws.onerror = () => {
      ws.close();
    };
  }, [showToast]);

  useEffect(() => {
    connect();
    return () => {
      if (reconnectTimerRef.current) window.clearTimeout(reconnectTimerRef.current);
      if (pingTimerRef.current) window.clearInterval(pingTimerRef.current);
      if (wsRef.current) wsRef.current.close();
    };
  }, [connect]);

  const updateName = useCallback(
    (displayName: string) => {
      const trimmed = displayName.trim();
      if (!trimmed) return;
      saveSession({ ...loadSession(), displayName: trimmed });
      send('UPDATE_NAME', { displayName: trimmed });
      showToast('info', `Nickname updated to ${trimmed}`);
    },
    [send, showToast],
  );

  const openTable = useCallback(
    (tableId: string, join: boolean, seatIndex?: number, buyIn?: number) => {
      activeTableIdRef.current = tableId;
      setHandReplay(null);
      setHandHistory([]);
      if (join) {
        send('JOIN_TABLE', { tableId, seatIndex, buyIn });
      } else {
        send('WATCH_TABLE', { tableId });
      }
      send('GET_HAND_HISTORY', { tableId, limit: 25 });
    },
    [send],
  );

  const closeTableView = useCallback(() => {
    if (activeTable && !activeTable.isSeated) {
      send('UNWATCH_TABLE', { tableId: activeTable.tableId });
    }
    activeTableIdRef.current = null;
    setActiveTable(null);
    setHandReplay(null);
    send('GET_LOBBY');
  }, [activeTable, send]);

  const leaveSeat = useCallback(
    (tableId: string) => {
      send('LEAVE_TABLE', { tableId });
      activeTableIdRef.current = null;
      setActiveTable(null);
      setHandReplay(null);
    },
    [send],
  );

  const deleteTable = useCallback(
    (tableId: string) => {
      send('DELETE_TABLE', { tableId });
    },
    [send],
  );

  const act = useCallback(
    (tableId: string, action: string, amount?: number) => {
      if (action === 'BET' || action === 'RAISE' || action === 'CALL' || action === 'ALL_IN') {
        sfx.chip();
      } else {
        sfx.card();
      }
      send('PLAYER_ACTION', { tableId, action, amount: amount ?? 0 });
    },
    [send],
  );

  return {
    status,
    identity,
    lobby,
    activeTable,
    activeTournament,
    setActiveTournament,
    handHistory,
    handReplay,
    setHandReplay,
    toast,
    send,
    updateName,
    openTable,
    closeTableView,
    leaveSeat,
    deleteTable,
    act,
  };
}
