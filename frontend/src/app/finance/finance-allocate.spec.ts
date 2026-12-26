import { describe, expect, it } from 'vitest';

import { decimalToMinor } from './finance-allocate';

describe('manual allocation amounts', () => {
  it('converts decimal text in exact minor units, including the supported maximum', () => {
    expect(decimalToMinor('21.3')).toBe('2130');
    expect(decimalToMinor('0.07')).toBe('7');
    expect(decimalToMinor('92233720368547758.07')).toBe('9223372036854775807');
  });

  it('rejects unrepresentable amounts and non-decimal input', () => {
    for (const amount of ['92233720368547758.08', '1e4', '0', '-2.00', '1.001', '', 'Infinity']) {
      expect(decimalToMinor(amount)).toBeNull();
    }
  });
});
