/**
 * Logs pushed to a private GitHub repository, the same way MegaOpen does it:
 *   <repo>/<device>/<timestamp>_<tag>.txt   (Contents API, one commit per file)
 * The token (fine-grained, Contents read/write on that one repository) is typed in on the
 * phone once and kept in the app's local storage; it is never part of the build.
 */

export const DEFAULT_LOG_REPO = 'Barbedx/renscan-logs';

const K_TOKEN = 'logpush.token';
const K_REPO = 'logpush.repo';
const K_DEVICE = 'logpush.device';

export interface LogPushSettings {
  repo: string;
  hasToken: boolean;
  device: string;
}

function deviceId(): string {
  let id = localStorage.getItem(K_DEVICE);
  if (!id) {
    const n = crypto.getRandomValues(new Uint16Array(1))[0];
    id = `rs-${n.toString(16).padStart(4, '0')}`;
    localStorage.setItem(K_DEVICE, id);
  }
  return id;
}

export function logPushSettings(): LogPushSettings {
  return {
    repo: localStorage.getItem(K_REPO) || DEFAULT_LOG_REPO,
    hasToken: !!localStorage.getItem(K_TOKEN),
    device: deviceId(),
  };
}

/** Empty token keeps the stored one; empty repo resets to the default. */
export function saveLogPushSettings(repo: string, token: string): void {
  repo = repo.trim();
  token = token.trim();
  if (repo && !/^[\w.-]+\/[\w.-]+$/.test(repo)) throw new Error('репозиторій має бути у вигляді owner/name');
  if (repo) localStorage.setItem(K_REPO, repo);
  else localStorage.removeItem(K_REPO);
  if (token) localStorage.setItem(K_TOKEN, token);
}

export function clearLogPushToken(): void {
  localStorage.removeItem(K_TOKEN);
}

function base64Utf8(text: string): string {
  const bytes = new TextEncoder().encode(text);
  let bin = '';
  for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(bin);
}

/** Returns the path of the created file. Throws with a readable message on failure. */
export async function uploadLog(text: string, tag: string): Promise<string> {
  const token = localStorage.getItem(K_TOKEN);
  if (!token) throw new Error('токен для логів не задано');
  const { repo, device } = logPushSettings();
  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  const path = `${device}/${stamp}_${tag.replace(/[^a-z0-9_-]/gi, '')}.txt`;
  let res: Response;
  try {
    res = await fetch(`https://api.github.com/repos/${repo}/contents/${path}`, {
      method: 'PUT',
      headers: {
        Authorization: `Bearer ${token}`,
        Accept: 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28',
      },
      body: JSON.stringify({ message: `${device} ${tag}`, content: base64Utf8(text) }),
    });
  } catch {
    throw new Error('немає інтернету');
  }
  if (res.status === 401) throw new Error('токен невірний або прострочений');
  if (res.status === 404) throw new Error(`репозиторій ${repo} не знайдено або токен не для нього`);
  if (!res.ok) throw new Error(`GitHub ${res.status}`);
  return `${repo}/${path}`;
}
