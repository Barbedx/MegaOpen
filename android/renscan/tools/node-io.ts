// Node-side stand-ins for what the app gets from the WebView: file access and an XML parser.
import fs from 'node:fs';
import { DOMParser } from '@xmldom/xmldom';
import type { RandomAccess } from '../src/db/pack.ts';
import type { XmlEl, XmlParse } from '../src/db/xml.ts';

export function fileSource(file: string): RandomAccess {
  const fd = fs.openSync(file, 'r');
  return {
    size: fs.fstatSync(fd).size,
    async read(offset, length) {
      const buf = Buffer.alloc(length);
      const n = fs.readSync(fd, buf, 0, length, offset);
      return new Uint8Array(buf.buffer, buf.byteOffset, n);
    },
  };
}

export const nodeXml: XmlParse = (text) => {
  const root = new DOMParser().parseFromString(text, 'text/xml').documentElement;
  if (!root) throw new Error('empty XML');
  return root as unknown as XmlEl;
};
