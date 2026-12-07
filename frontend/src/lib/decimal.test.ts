import { describe, expect, it } from 'vitest';
import {
  compareDecimal, decimalPlaces, isDecimal, isMultipleOf, isPositive, isZero, multiply, roundDownToMultiple, roundUpToMultiple,
  subtract,
} from './decimal';

describe('decimal', () => {
  it('recognises plain non-negative decimals only', () => {
    for (const ok of ['0', '1', '0.5', '65000.25', '007.10']) expect(isDecimal(ok)).toBe(true);
    for (const bad of ['', '-1', '1e5', '.5', '5.', '1,5', ' 1', 'abc', '1.2.3']) expect(isDecimal(bad)).toBe(false);
  });

  it('compares exactly, ignoring trailing zeros', () => {
    expect(compareDecimal('1.50', '1.5')).toBe(0);
    expect(compareDecimal('50000.01', '50000.009')).toBe(1);
    expect(compareDecimal('9.99', '10')).toBe(-1);
    expect(compareDecimal('0.30000000000000004', '0.3')).toBe(1);
  });

  it('checks multiples exactly where floating point fails', () => {
    expect(0.3 % 0.1).not.toBe(0); // the reason this module exists
    expect(isMultipleOf('0.3', '0.1')).toBe(true);
    expect(isMultipleOf('65000.25', '0.01')).toBe(true);
    expect(isMultipleOf('65000.255', '0.01')).toBe(false);
    expect(isMultipleOf('0.00015', '0.0001')).toBe(false);
    expect(isMultipleOf('4500.75', '0.25')).toBe(true);
    expect(isMultipleOf('4500.10', '0.25')).toBe(false);
  });

  it('multiplies and subtracts without rounding', () => {
    expect(multiply('65000.25', '0.5')).toBe('32500.125');
    expect(multiply('0.1', '0.2')).toBe('0.02');
    expect(multiply('100', '0')).toBe('0');
    expect(subtract('50010', '50000.5')).toBe('9.5');
    expect(subtract('1', '1.25')).toBe('-0.25');
    expect(subtract('3', '3.00')).toBe('0');
  });

  it('knows zero, positive and decimal places', () => {
    expect(isZero('0.000')).toBe(true);
    expect(isPositive('0.0001')).toBe(true);
    expect(isPositive('0')).toBe(false);
    expect(isPositive('-1')).toBe(false);
    expect(decimalPlaces('0.0001')).toBe(4);
    expect(decimalPlaces('1')).toBe(0);
  });

  it('rejects malformed input loudly', () => {
    expect(() => compareDecimal('abc', '1')).toThrow();
    expect(() => isMultipleOf('1', '0')).toThrow();
  });
});

describe('rounding to a step', () => {
  it('rounds up and down to multiples exactly', () => {
    expect(roundUpToMultiple('42926.013', '0.01')).toBe('42926.02');
    expect(roundDownToMultiple('52465.127', '0.01')).toBe('52465.12');
    expect(roundUpToMultiple('70.2', '0.01')).toBe('70.2');    // already on the grid: unchanged
    expect(roundDownToMultiple('4500.10', '0.25')).toBe('4500');
    expect(roundUpToMultiple('4500.10', '0.25')).toBe('4500.25');
  });
});
