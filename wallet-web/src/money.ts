/** Amounts travel in kuruş (1 TRY = 100 kuruş), so no money is ever a floating-point number. */

/**
 * Reads what a person typed: "100", "100,50" or "100.5". Thousands separators are not accepted, because "1.000" could
 * mean one lira or a thousand.
 *
 * @returns the amount in kuruş, or null if the text is not a positive amount
 */
export function parseAmount(text: string): number | null {
  const t = text.trim().replace(/\s+/g, '');
  const match = /^(\d{1,9})(?:[.,](\d{1,2}))?$/.exec(t);
  if (!match) {
    return null;
  }
  const kurus = Number(match[1]) * 100 + Number((match[2] ?? '').padEnd(2, '0'));
  return kurus > 0 ? kurus : null;
}

export function formatMoney(kurus: number, locale: string, currency = 'TRY'): string {
  return new Intl.NumberFormat(locale, { style: 'currency', currency, currencyDisplay: 'narrowSymbol' }).format(kurus / 100);
}

/** With a sign in front, for movements: +100,00 ₺ or −40,00 ₺. */
export function formatSigned(kurus: number, locale: string, currency = 'TRY'): string {
  return (kurus > 0 ? '+' : kurus < 0 ? '−' : '') + formatMoney(Math.abs(kurus), locale, currency);
}
