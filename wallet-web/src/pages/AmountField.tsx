import { useI18n } from '../i18n';
import { parseAmount } from '../money';
import { Field } from '../ui';

export const MAX_AMOUNT = 5_000_000;

/** @returns the amount in kuruş, or an error message for what was typed */
export function checkAmount(text: string, t: ReturnType<typeof useI18n>['t']): { amount: number | null; error: string | null } {
  const amount = parseAmount(text);
  if (amount === null) {
    return { amount: null, error: t('form.amount.invalid') };
  }
  if (amount > MAX_AMOUNT) {
    return { amount: null, error: t('form.amount.tooMuch') };
  }
  return { amount, error: null };
}

export function AmountField({ value, onChange, error }: { value: string; onChange: (v: string) => void; error: string | null }) {
  const { t } = useI18n();
  return (
    <Field label={t('form.amount')} hint={t('form.amount.hint')} error={error}>
      {(p) => <input {...p} className="amount-input" type="text" inputMode="decimal" autoComplete="off" value={value}
                     onChange={(e) => onChange(e.target.value)} />}
    </Field>
  );
}
