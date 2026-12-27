/**
 * The small part of the DOM the database code needs. The browser's DOMParser and
 * @xmldom/xmldom (used by tools and tests) both satisfy it.
 */
export interface XmlEl {
  readonly tagName: string;
  readonly childNodes: ArrayLike<{ readonly nodeType: number }>;
  getAttribute(name: string): string | null;
  hasAttribute(name: string): boolean;
  getElementsByTagName(name: string): ArrayLike<XmlEl>;
  readonly textContent: string | null;
}

export type XmlParse = (text: string) => XmlEl;

/** Parser for the app (WebView); tools pass their own. */
export const browserXml: XmlParse = (text) => {
  const doc = new DOMParser().parseFromString(text, 'text/xml');
  if (doc.getElementsByTagName('parsererror').length) throw new Error('пошкоджений XML у базі');
  return doc.documentElement as unknown as XmlEl;
};

export const attr = (e: XmlEl, name: string): string => e.getAttribute(name) ?? '';

/** All descendants with this tag, in document order. */
export function all(e: XmlEl, tag: string): XmlEl[] {
  return Array.from(e.getElementsByTagName(tag));
}

/** First descendant with this tag. */
export function first(e: XmlEl, tag: string): XmlEl | undefined {
  return e.getElementsByTagName(tag)[0];
}
