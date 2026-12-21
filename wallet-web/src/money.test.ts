import { formatMoney, formatSigned, parseAmount } from './money';

describe('parseAmount', () => {
  it('reads lira and kuruş with a comma or a point', () => {
    expect(parseAmount('100')).toBe(10_000);
    expect(parseAmount('100,5')).toBe(10_050);
    expect(parseAmount(' 100.50 ')).toBe(10_050);
    expect(parseAmount('0,01')).toBe(1);
  });

  it('refuses what could be read two ways or is not money', () => {
    expect(parseAmount('1.000')).toBeNull();
    expect(parseAmount('1,005')).toBeNull();
    expect(parseAmount('0')).toBeNull();
    expect(parseAmount('-5')).toBeNull();
    expect(parseAmount('abc')).toBeNull();
    expect(parseAmount('')).toBeNull();
  });

  it('never goes through a floating-point number', () => {
    // 0.29 * 100 is 28.999999999999996 in floating point.
    expect(parseAmount('0,29')).toBe(29);
    expect(parseAmount('1,15')).toBe(115);
  });
});

describe('formatMoney', () => {
  it('writes kuruş as lira in the reader’s language', () => {
    // Browsers put a no-break space in some locales; it does not matter here.
    const plain = (s: string) => s.replace(/\u00a0/g, ' ');
    expect(plain(formatMoney(10_050, 'tr-TR'))).toBe('₺100,50');
    expect(plain(formatSigned(-4_000, 'tr-TR'))).toBe('−₺40,00');
    expect(plain(formatSigned(275, 'en-GB'))).toBe('+₺2.75');
  });
});
