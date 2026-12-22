import React from 'react';
import { BotDescriptor } from '../types';

interface BotSelectOptionsProps {
  bots?: BotDescriptor[];
  includeMixed?: boolean;
}

const FALLBACK_BOTS: Array<{ type: string; label: string }> = [
  { type: 'BALANCED', label: 'Balanced' },
  { type: 'TAG', label: 'Tight-Aggressive (TAG)' },
  { type: 'LAG', label: 'Loose-Aggressive (LAG)' },
  { type: 'GTO_MATH', label: 'GTO-Math Bot' },
  { type: 'RANDOM', label: 'Random Baseline' },
  { type: 'NEURAL', label: 'Neural Bot (RL)' },
];

export const BotSelectOptions: React.FC<BotSelectOptionsProps> = ({ bots, includeMixed = false }) => {
  const options = bots && bots.length > 0 ? bots : FALLBACK_BOTS;
  return (
    <>
      {includeMixed && <option value="MIXED">Mixed Styles</option>}
      {options.map((bot) => (
        <option key={bot.type} value={bot.type}>
          {bot.label}
        </option>
      ))}
    </>
  );
};
