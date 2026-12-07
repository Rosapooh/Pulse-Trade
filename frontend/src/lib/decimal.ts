// Exact arithmetic on non-negative decimal strings ("65000.25") using BigInt.
// Floating point would get tick/lot checks wrong: 0.3 % 0.1 !== 0 in JavaScript.

const DECIMAL = /^\d+(\.\d+)?$/;

interface Scaled {
  units: bigint; // value × 10^scale
  scale: number;
}

/** True for plain non-negative decimals like "0.5" or "65000.25" (no sign, exponent or spaces). */
export function isDecimal(value: string): boolean {
  return DECIMAL.test(value);
}

function parse(value: string): Scaled {
  if (!isDecimal(value)) {
    throw new Error(`Not a decimal: "${value}"`);
  }
  const [int, frac = ''] = value.split('.');
  return { units: BigInt(int + frac), scale: frac.length };
}

function align(a: Scaled, b: Scaled): [bigint, bigint, number] {
  const scale = Math.max(a.scale, b.scale);
  return [a.units * 10n ** BigInt(scale - a.scale), b.units * 10n ** BigInt(scale - b.scale), scale];
}

/** -1, 0 or 1. "1.50" equals "1.5". */
export function compareDecimal(a: string, b: string): number {
  const [x, y] = align(parse(a), parse(b));
  return x === y ? 0 : x < y ? -1 : 1;
}

export function isPositive(value: string): boolean {
  return isDecimal(value) && parse(value).units > 0n;
}

export function isZero(value: string): boolean {
  return isDecimal(value) && parse(value).units === 0n;
}

/** True if value is a whole number of steps, e.g. isMultipleOf("65000.25", "0.01"). */
export function isMultipleOf(value: string, step: string): boolean {
  const [v, s] = align(parse(value), parse(step));
  if (s === 0n) {
    throw new Error('step must be positive');
  }
  return v % s === 0n;
}

export function multiply(a: string, b: string): string {
  const x = parse(a);
  const y = parse(b);
  return format(x.units * y.units, x.scale + y.scale);
}

/** Number of decimal places in a step, e.g. "0.0001" → 4 (for input hints). */
export function decimalPlaces(step: string): number {
  return parse(step).scale;
}

/** Formats units/10^scale without trailing zeros: (650002500n, 4) → "65000.25". */
function format(units: bigint, scale: number): string {
  const digits = units.toString().padStart(scale + 1, '0');
  const int = digits.slice(0, digits.length - scale);
  const frac = digits.slice(digits.length - scale).replace(/0+$/, '');
  return frac ? `${int}.${frac}` : int;
}

/** a − b (may be negative, e.g. "-0.5"). */
export function subtract(a: string, b: string): string {
  const x = parse(a);
  const y = parse(b);
  const [u, v, scale] = align(x, y);
  const diff = u - v;
  return diff < 0n ? `-${format(-diff, scale)}` : format(diff, scale);
}

/** a + b, exact. */
export function add(a: string, b: string): string {
  const [u, v, scale] = align(parse(a), parse(b));
  return format(u + v, scale);
}

/** Smallest multiple of `step` that is >= value (non-negative values). */
export function roundUpToMultiple(value: string, step: string): string {
  const [v, s, scale] = align(parse(value), parse(step));
  const units = ((v + s - 1n) / s) * s;
  return format(units, scale);
}

/** Largest multiple of `step` that is <= value (non-negative values). */
export function roundDownToMultiple(value: string, step: string): string {
  const [v, s, scale] = align(parse(value), parse(step));
  return format((v / s) * s, scale);
}

/**
 * a ÷ b rounded DOWN to a multiple of `step`, exactly. E.g. how much BTC $1,000 buys at 47,000
 * in 0.0001 lots: floorDiv('1000', '47000', '0.0001') → '0.0212'. Never more than affordable.
 */
export function floorDiv(a: string, b: string, step: string): string {
  const x = parse(a);
  const y = parse(b);
  const s = parse(step);
  const scale = Math.max(x.scale, y.scale, s.scale);
  const up = (v: Scaled) => v.units * 10n ** BigInt(scale - v.scale);
  const [A, B, S] = [up(x), up(y), up(s)];
  if (B === 0n || S === 0n) {
    throw new Error('division by zero');
  }
  const k = (A * 10n ** BigInt(scale)) / (B * S); // floor for non-negative values
  return format(k * S, scale);
}
