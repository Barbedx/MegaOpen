// @vitest-environment happy-dom
/** The UCH's screens, the longest of release.test.ts's walks, in a file of its own. */
import { OWN, walkScreens } from './walk';

walkScreens(OWN.filter(([, tx]) => tx === '745'));
