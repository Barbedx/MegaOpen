/**
 * Evaluator for the formulas stored in the CLIP database ("Computation" values).
 *
 * Grammar and precedence follow pyren3's mod_ply.py (lowest to highest):
 *   ?:   ||   &&   &   == !=   < > <= >=   + -   * /   **   #   unary -
 * where `a # n` is "bit n of a". Unlike pyren, mnemonics are real variables, not text pasted
 * into the formula, so a value can never be re-read as a different token.
 */

export type CalcValue = number | string;

export interface CalcResult {
  value: CalcValue;
  /** True when Python would have produced a float (a division or a float literal took part). */
  float: boolean;
}

export class CalcError extends Error {}

interface Num {
  n: number;
  f: boolean;
}
type V = Num | string;

type Node =
  | { k: 'num'; v: Num }
  | { k: 'str'; v: string }
  | { k: 'var'; name: string }
  | { k: 'neg'; a: Node }
  | { k: 'bin'; op: string; a: Node; b: Node }
  | { k: 'cond'; c: Node; a: Node; b: Node }
  | { k: 'fn'; fn: string; a: Node }
  | { k: 'fmt'; a: Node; len: number; fmt: string };

interface Tok {
  t: 'num' | 'str' | 'var' | 'op' | 'fn' | 'fmt' | 'end';
  s: string;
  num?: Num;
  args?: string[];
}

const OPS = ['||', '&&', '==', '!=', '<=', '>=', '**', '+', '-', '*', '/', '&', '#', '?', ':', '(', ')', '<', '>'];
const HEX_WORD = /^[0-9a-fA-F]+$/;

function tokenize(src: string, names: string[]): Tok[] {
  const byLength = [...names].filter(Boolean).sort((a, b) => b.length - a.length);
  const isVar = (s: string) => byLength.includes(s);
  const out: Tok[] = [];
  let i = 0;
  while (i < src.length) {
    const rest = src.slice(i);
    let m: RegExpExecArray | null;
    if (/\s/.test(src[i])) {
      i++;
    } else if ((m = /^\$(HexaToAscii|HexaToUTF8|HexaToString|HexaToDec)\$\(([^()]*)\)/.exec(rest))) {
      out.push({ t: 'fn', s: m[1], args: [m[2].trim()] });
      i += m[0].length;
    } else if ((m = /^\$\(([^()]*)\)/.exec(rest))) {
      out.push({ t: 'fmt', s: '$', args: m[1].split(',').map((a) => a.trim()) });
      i += m[0].length;
    } else if ((m = /^"([^"]*)"/.exec(rest)) || (m = /^'([^']*)'/.exec(rest))) {
      out.push({ t: 'str', s: m[1] });
      i += m[0].length;
    } else if ((m = /^0x[0-9a-fA-F]+/.exec(rest))) {
      out.push({ t: 'num', s: m[0], num: { n: parseInt(m[0], 16), f: false } });
      i += m[0].length;
    } else {
      const v = byLength.find((n) => rest.startsWith(n));
      if (v) {
        out.push({ t: 'var', s: v });
        i += v.length;
      } else if ((m = /^\d*\.\d+(E[+-]?\d+)?/.exec(rest))) {
        out.push({ t: 'num', s: m[0], num: { n: parseFloat(m[0]), f: true } });
        i += m[0].length;
      } else if ((m = /^[A-Za-z0-9_]+/.exec(rest))) {
        const w = m[0];
        if (/^\d+$/.test(w)) out.push({ t: 'num', s: w, num: { n: parseInt(w, 10), f: false } });
        else if (HEX_WORD.test(w)) out.push({ t: 'str', s: w });
        else out.push({ t: 'num', s: w, num: { n: 0, f: false } }); // unknown name, as in pyren
        i += w.length;
      } else {
        const op = OPS.find((o) => rest.startsWith(o));
        if (op) {
          out.push({ t: 'op', s: op });
          i += op.length;
        } else if (src[i] === '=') {
          out.push({ t: 'op', s: '==' });
          i++;
        } else {
          i++; // illegal character: skipped, as pyren's lexer does
        }
      }
    }
  }
  for (const t of out) {
    if (t.t === 'fn' || t.t === 'fmt') t.args![0] = isVar(t.args![0]) ? `\0${t.args![0]}` : t.args![0];
  }
  out.push({ t: 'end', s: '' });
  return out;
}

const BP: Record<string, number> = {
  '?': 1,
  '||': 2,
  '&&': 3,
  '&': 4,
  '==': 5,
  '!=': 5,
  '<': 6,
  '>': 6,
  '<=': 6,
  '>=': 6,
  '+': 7,
  '-': 7,
  '*': 8,
  '/': 8,
  '**': 9,
  '#': 10,
};
const UNARY_BP = 11;

function parse(tokens: Tok[]): Node {
  let p = 0;
  const peek = () => tokens[p];
  const next = () => tokens[p++];
  const refOrText = (a: string): Node => (a[0] === '\0' ? { k: 'var', name: a.slice(1) } : { k: 'str', v: a });

  function primary(): Node {
    const t = next();
    switch (t.t) {
      case 'num':
        return { k: 'num', v: t.num! };
      case 'str':
        return { k: 'str', v: t.s };
      case 'var':
        return { k: 'var', name: t.s };
      case 'fn':
        return { k: 'fn', fn: t.s, a: refOrText(t.args![0]) };
      case 'fmt':
        return { k: 'fmt', a: refOrText(t.args![0]), len: parseInt(t.args![1] ?? '0', 10) || 0, fmt: t.args![2] ?? 'STD' };
      case 'op':
        if (t.s === '(') {
          const e = expr(0);
          if (next().s !== ')') throw new CalcError('немає закритої дужки');
          return e;
        }
        if (t.s === '-') return { k: 'neg', a: expr(UNARY_BP) };
    }
    throw new CalcError(`неочікуване "${t.s}"`);
  }

  function expr(minBp: number): Node {
    let left = primary();
    for (;;) {
      const t = peek();
      if (t.t !== 'op') break;
      const bp = BP[t.s];
      if (bp === undefined || bp <= minBp) break;
      next();
      if (t.s === '?') {
        const a = expr(0);
        if (next().s !== ':') throw new CalcError('немає ":" у виразі');
        left = { k: 'cond', c: left, a, b: expr(0) };
      } else {
        left = { k: 'bin', op: t.s, a: left, b: expr(bp) };
      }
    }
    return left;
  }

  const e = expr(0);
  if (peek().t !== 'end') throw new CalcError(`зайве "${peek().s}"`);
  return e;
}

const int = (n: number): Num => ({ n, f: false });

/** A hex string (identification bytes, HEXSTR literal) used as a number. */
function toNum(v: V): Num {
  if (typeof v !== 'string') return v;
  if (HEX_WORD.test(v)) return int(parseInt(v, 16));
  throw new CalcError(`"${v}" не число`);
}

function text(v: V): string {
  if (typeof v === 'string') return v;
  return v.f && Number.isInteger(v.n) ? v.n.toFixed(1) : String(v.n);
}

const truthy = (v: V) => (typeof v === 'string' ? v.length > 0 : v.n !== 0);

function equal(a: V, b: V): boolean {
  if (typeof a === 'string' && typeof b === 'string') return a === b;
  try {
    return toNum(a).n === toNum(b).n;
  } catch {
    return false;
  }
}

function hexBytes(v: V): number[] {
  let h = typeof v === 'string' ? v.replace(/\s/g, '') : Math.trunc(v.n).toString(16);
  if (!HEX_WORD.test(h)) return [];
  if (h.length % 2) h = `0${h}`;
  return h.match(/../g)!.map((b) => parseInt(b, 16));
}

const ascii = (bytes: number[]) =>
  String.fromCharCode(...bytes)
    .replace(/\0+$/, '')
    .replace(/[\x00-\x1f]/g, ' ');

function evalNode(n: Node, vars: Record<string, CalcValue>): V {
  switch (n.k) {
    case 'num':
      return n.v;
    case 'str':
      return n.v;
    case 'var': {
      const v = vars[n.name];
      if (v === undefined) throw new CalcError(`немає значення ${n.name}`);
      return typeof v === 'string' ? v : int(v);
    }
    case 'neg': {
      const a = toNum(evalNode(n.a, vars));
      return { n: -a.n, f: a.f };
    }
    case 'cond':
      return truthy(evalNode(n.c, vars)) ? evalNode(n.a, vars) : evalNode(n.b, vars);
    case 'fn': {
      const a = evalNode(n.a, vars);
      // pyren returns the hex text unchanged for HexaToString and HexaToDec; kept as is.
      if (n.fn === 'HexaToUTF8') {
        return new TextDecoder().decode(new Uint8Array(hexBytes(a))).replace(/\0+$/, '');
      }
      if (n.fn !== 'HexaToAscii') return typeof a === 'string' ? a : text(a);
      return ascii(hexBytes(a));
    }
    case 'fmt': {
      // $(mnemonic, byteCount, STD | ASCIIHEX | ASCIIDEC): pyren cannot evaluate these at all.
      const bytes = hexBytes(evalNode(n.a, vars));
      const part = n.len > 0 ? bytes.slice(0, n.len) : bytes;
      if (n.fmt === 'ASCIIHEX') return part.map((b) => b.toString(16).padStart(2, '0').toUpperCase()).join('');
      if (n.fmt === 'ASCIIDEC') return String(part.reduce((acc, b) => acc * 256 + b, 0));
      return ascii(part);
    }
    case 'bin': {
      const a = evalNode(n.a, vars);
      const b = evalNode(n.b, vars);
      switch (n.op) {
        case '||':
          return int(truthy(a) || truthy(b) ? 1 : 0);
        case '&&':
          return int(truthy(a) && truthy(b) ? 1 : 0);
        case '==':
          return int(equal(a, b) ? 1 : 0);
        case '!=':
          return int(equal(a, b) ? 0 : 1);
        case '+':
          if (typeof a === 'string' || typeof b === 'string') return text(a) + text(b);
      }
      if (typeof a === 'string' && typeof b === 'string' && '<=>='.includes(n.op)) {
        return int((n.op === '<' ? a < b : n.op === '>' ? a > b : n.op === '<=' ? a <= b : a >= b) ? 1 : 0);
      }
      const x = toNum(a);
      const y = toNum(b);
      const f = x.f || y.f;
      switch (n.op) {
        case '<':
          return int(x.n < y.n ? 1 : 0);
        case '>':
          return int(x.n > y.n ? 1 : 0);
        case '<=':
          return int(x.n <= y.n ? 1 : 0);
        case '>=':
          return int(x.n >= y.n ? 1 : 0);
        case '+':
          return { n: x.n + y.n, f };
        case '-':
          return { n: x.n - y.n, f };
        case '*':
          return { n: x.n * y.n, f };
        case '/':
          if (y.n === 0) throw new CalcError('ділення на нуль');
          return { n: x.n / y.n, f: true };
        case '**':
          return { n: x.n ** y.n, f: f || y.n < 0 };
        case '&':
          return int(Number(BigInt(Math.trunc(x.n)) & BigInt(Math.trunc(y.n))));
        case '#':
          return int(Math.abs(Math.floor(Math.trunc(x.n) / 2 ** Math.trunc(y.n)) % 2));
      }
      throw new CalcError(`невідомий оператор ${n.op}`);
    }
  }
}

/**
 * [expression] over [names] in postfix, for an evaluator with no parser (Companion's poller): integers,
 * `v<index in names>`, the operators, and `?` for "c a b" -> c ? a : b. Throws on what is not plain
 * integer arithmetic (texts, fractions, functions).
 */
export function postfix(expression: string, names: string[]): string {
  const out: string[] = [];
  const walk = (n: Node): void => {
    if (n.k === 'num' && !n.v.f) out.push(String(n.v.n));
    else if (n.k === 'var') out.push(`v${names.indexOf(n.name)}`);
    else if (n.k === 'bin' && ['||', '&&', '&', '==', '!=', '#'].includes(n.op)) {
      walk(n.a);
      walk(n.b);
      out.push(n.op);
    } else if (n.k === 'cond') {
      walk(n.c);
      walk(n.a);
      walk(n.b);
      out.push('?');
    } else throw new CalcError(`"${expression}" не ціла арифметика`);
  };
  walk(parse(tokenize(expression, names)));
  return out.join(' ');
}

const cache = new Map<string, Node>();

/**
 * Evaluate a database formula. `vars` holds every mnemonic the formula may mention:
 * a number for a measured value, or a hex string for raw bytes (identifications).
 */
export function calculate(expression: string, vars: Record<string, CalcValue> = {}): CalcResult {
  const names = Object.keys(vars);
  const key = `${expression}\0${names.join('\0')}`;
  let ast = cache.get(key);
  if (!ast) {
    ast = parse(tokenize(expression, names));
    if (cache.size > 5000) cache.clear();
    cache.set(key, ast);
  }
  const v = evalNode(ast, vars);
  return typeof v === 'string' ? { value: v, float: false } : { value: v.n, float: v.f };
}
