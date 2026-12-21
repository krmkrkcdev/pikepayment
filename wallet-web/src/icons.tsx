/** Line icons drawn inline, so the page loads nothing from other sites. All are decorative: text says the same. */

type Props = { size?: number };

function Icon({ size = 20, children }: Props & { children: React.ReactNode }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2"
         strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false">
      {children}
    </svg>
  );
}

export const CardIcon = (p: Props) => <Icon {...p}><rect x="2" y="5" width="20" height="14" rx="2" /><path d="M2 10h20" /></Icon>;
export const SendIcon = (p: Props) => <Icon {...p}><path d="M22 2 11 13" /><path d="M22 2 15 22l-4-9-9-4z" /></Icon>;
export const BankIcon = (p: Props) => <Icon {...p}><path d="M3 21h18" /><path d="M5 21V10M9 21V10M15 21V10M19 21V10" /><path d="m12 3 9 5H3z" /></Icon>;
export const InIcon = (p: Props) => <Icon {...p}><path d="M12 5v14" /><path d="m19 12-7 7-7-7" /></Icon>;
export const OutIcon = (p: Props) => <Icon {...p}><path d="M12 19V5" /><path d="m5 12 7-7 7 7" /></Icon>;
export const CheckIcon = (p: Props) => <Icon {...p}><path d="M20 6 9 17l-5-5" /></Icon>;
export const ClockIcon = (p: Props) => <Icon {...p}><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></Icon>;
export const CrossIcon = (p: Props) => <Icon {...p}><path d="M18 6 6 18M6 6l12 12" /></Icon>;
export const BackIcon = (p: Props) => <Icon {...p}><path d="m15 18-6-6 6-6" /></Icon>;
export const LedgerIcon = (p: Props) => <Icon {...p}><path d="M4 4h12a4 4 0 0 1 4 4v12H8a4 4 0 0 1-4-4z" /><path d="M8 9h8M8 13h8" /></Icon>;
export const ArrowIcon = (p: Props) => <Icon {...p}><path d="M5 12h14" /><path d="m13 6 6 6-6 6" /></Icon>;
