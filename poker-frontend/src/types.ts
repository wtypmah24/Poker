export type ConnectionStatus = 'connecting' | 'connected' | 'reconnecting' | 'offline';

export interface BotDescriptor {
  type: string;
  label: string;
  style: string;
  description: string;
}

export interface TableSummary {
  tableId: string;
  name: string;
  mode: 'CASH' | 'SNG' | 'MTT';
  tournamentId?: string;
  smallBlind: number;
  bigBlind: number;
  ante: number;
  startingStack: number;
  maxSeats: number;
  occupiedSeats: number;
  botCount: number;
  spectators: number;
  phase: string;
  handNumber: number;
  totalPot: number;
}

export interface BlindLevel {
  level: number;
  smallBlind: number;
  bigBlind: number;
  ante: number;
  durationSeconds: number;
}

export interface Payout {
  place: number;
  percentage: number;
  chips: number;
}

export interface TournamentPlayerRow {
  playerId: string;
  displayName: string;
  isBot: boolean;
  chips: number;
  status: string;
  finishPlace: number;
  prizeChips: number;
  tableId?: string;
}

export interface TournamentSummary {
  tournamentId: string;
  name: string;
  type: 'SNG' | 'MTT';
  status: 'REGISTERING' | 'RUNNING' | 'COMPLETED';
  maxPlayers: number;
  playersPerTable: number;
  registeredCount: number;
  remainingPlayers: number;
  startingStack: number;
  prizePool: number;
  blindSpeed: string;
  currentLevel: number;
  activeBlindLevel: BlindLevel;
  nextLevelSeconds: number;
  tableIds: string[];
  payouts: Payout[];
  standings: TournamentPlayerRow[];
  registeredPlayerIds: string[];
}

export interface LobbySnapshot {
  cashTables: TableSummary[];
  tournaments: TournamentSummary[];
  bots: BotDescriptor[];
  onlinePlayers: number;
}

export interface ConnectedPayload {
  playerId: string;
  sessionToken: string;
  displayName: string;
  activeTableId?: string;
  activeTournamentId?: string;
}

export interface LegalActions {
  canFold: boolean;
  canCheck: boolean;
  canCall: boolean;
  callAmount: number;
  callToTotal: number;
  canBet: boolean;
  minBet: number;
  maxBet: number;
  canRaise: boolean;
  minRaise: number;
  maxRaise: number;
  canAllIn: boolean;
  allInToTotal: number;
  isFullRaiseAllowed: boolean;
}

export interface PotDto {
  amount: number;
  eligiblePlayerIds: string[];
}

export interface SeatDto {
  seatIndex: number;
  playerId: string;
  displayName: string;
  isBot: boolean;
  isOnline: boolean;
  stack: number;
  status: string;
  sitOutNextHand: boolean;
  streetContribution: number;
  totalContribution: number;
  isDealer: boolean;
  isSmallBlind: boolean;
  isBigBlind: boolean;
  isCurrentTurn: boolean;
  hasHoleCards: boolean;
  holeCards: string[];
  lastAction?: string;
  lastActionAmount: number;
}

export interface ShowdownDto {
  playerId: string;
  holeCards: string[];
  category: string;
  description: string;
  bestFive: string[];
  totalWon: number;
}

export interface ActionLogEntry {
  id: number;
  handNumber: number;
  kind: string;
  message: string;
}

export interface CurrentHandDto {
  category: string;
  displayName: string;
  description: string;
  bestCards: string[];
}

export interface HudStats {
  playerId: string;
  displayName: string;
  handsPlayed: number;
  handsWon: number;
  handWinPercent: number;
  netChips: number;
  netBb: number;
  bbPer100: number;
  vpipPercent: number;
  pfrPercent: number;
  threeBetPercent: number;
  aggressionFactor: number;
  wtsdPercent: number;
  wsdPercent: number;
  wwsfPercent: number;
  cbetFlopPercent: number;
  foldToCbetFlopPercent: number;
  flopAfqPercent: number;
  turnAfqPercent: number;
  riverAfqPercent: number;
  foldToRiverBetPercent: number;
  allInCount: number;
  biggestPotWon: number;
  bestHandDescription: string;
}

export interface TableDeletedPayload {
  tableId: string;
  name: string;
}

export interface TableViewDto {
  tableId: string;
  name: string;
  mode: 'CASH' | 'SNG' | 'MTT';
  tournamentId?: string;
  viewerPlayerId: string;
  isSeated: boolean;
  maxSeats: number;
  smallBlind: number;
  bigBlind: number;
  ante: number;
  startingStack: number;
  allowRebuy: boolean;
  handNumber: number;
  phase: string;
  buttonSeat: number;
  smallBlindSeat: number;
  bigBlindSeat: number;
  activeSeat: number;
  activePlayerId?: string;
  currentBet: number;
  minRaiseIncrement: number;
  totalPot: number;
  pots: PotDto[];
  communityCards: string[];
  myHoleCards: string[];
  myCurrentHand?: CurrentHandDto | null;
  seats: SeatDto[];
  legalActions: LegalActions;
  showdownHands: ShowdownDto[];
  winnerIds: string[];
  recentLogs: ActionLogEntry[];
  spectatorCount: number;
  tournamentLevel: number;
  tournamentNextLevelSeconds: number;
  tournamentStatus?: string;
  playerStats: HudStats[];
}

export interface HandSummary {
  tableId: string;
  handNumber: number;
  seed: number;
  totalPot: number;
  communityCards: string[];
  winnerNames: string[];
  winningHand: string;
  reachedShowdown: boolean;
  actionCount: number;
}

export interface ReplayStep {
  stepIndex: number;
  phase: string;
  label: string;
  board: string[];
  actorName?: string;
  action: string;
  amount: number;
}

export interface HandReplayDto {
  tableId: string;
  handNumber: number;
  seed: number;
  smallBlind: number;
  bigBlind: number;
  totalPot: number;
  communityCards: string[];
  steps: ReplayStep[];
  finalWinners: string[];
}

export interface WsEnvelope<T = unknown> {
  type: string;
  requestId?: string;
  payload: T;
}
