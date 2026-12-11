import { describe, expect, it } from 'vitest';

import { MinorPipe } from './presentation';

describe('MinorPipe', () => {
  it('formats signed values and aggregate amounts larger than Number can represent', () => {
    const pipe = new MinorPipe();
    expect(pipe.transform('18446744073709551614', 'CAD')).toBe('CAD 184,467,440,737,095,516.14');
    expect(pipe.transform('-1')).toBe('−0.01');
    expect(pipe.transform(null)).toBe('—');
  });
});
