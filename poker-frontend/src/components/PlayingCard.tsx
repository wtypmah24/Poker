import React from 'react';

const SUIT_SYMBOLS: Record<string, string> = {
  c: '♣',
  d: '♦',
  h: '♥',
  s: '♠',
};

interface PlayingCardProps {
  code?: string;
  hidden?: boolean;
  size?: 'sm' | 'md' | 'lg';
  fourColor?: boolean;
  highlighted?: boolean;
}

export const PlayingCard: React.FC<PlayingCardProps> = ({
  code,
  hidden = false,
  size = 'md',
  fourColor = true,
  highlighted = false,
}) => {
  if (hidden || !code || code.length < 2) {
    return (
      <div className={`playing-card card-back card-${size}`} aria-label="Hidden card">
        <div className="card-back-pattern" />
      </div>
    );
  }

  const rankChar = code[0] === 'T' ? '10' : code[0];
  const suitChar = code[1].toLowerCase();
  const suitSymbol = SUIT_SYMBOLS[suitChar] ?? suitChar;

  let colorClass = 'suit-black';
  if (suitChar === 'h') colorClass = 'suit-red';
  else if (suitChar === 'd') colorClass = fourColor ? 'suit-blue' : 'suit-red';
  else if (suitChar === 'c') colorClass = fourColor ? 'suit-green' : 'suit-black';

  return (
    <div
      className={`playing-card card-face card-${size} ${colorClass} ${highlighted ? 'card-highlight' : ''}`}
      aria-label={`${rankChar} of ${suitChar}`}
    >
      <div className="card-corner card-top">
        <span className="card-rank">{rankChar}</span>
        <span className="card-suit-sm">{suitSymbol}</span>
      </div>
      <div className="card-center-suit">{suitSymbol}</div>
      <div className="card-corner card-bottom">
        <span className="card-rank">{rankChar}</span>
        <span className="card-suit-sm">{suitSymbol}</span>
      </div>
    </div>
  );
};
