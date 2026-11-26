/**
 * 应用版本号与 GitHub Release 更新检查。
 *
 * 唯一来源是 `src-tauri/tauri.conf.json` 的 `version`：`vite.config.ts` 在构建时把它注入成
 * `__APP_VERSION__`。Tauri 窗口里优先用 `getVersion()`，这个常量负责兜底。
 */
export const APP_VERSION: string = __APP_VERSION__;

export const GITHUB_REPO = 'JeremyWangCY/Parink';
export const RELEASES_PAGE_URL = `https://github.com/${GITHUB_REPO}/releases`;

export interface UpdateCheckResult {
  hasUpdate: boolean;
  currentVersion: string;
  latestVersion: string;
  releaseUrl: string;
  downloadUrl: string | null;
  assetName: string | null;
  notes: string;
  publishedAt: string | null;
}

interface GithubReleaseAsset {
  name?: string;
  browser_download_url?: string;
}

interface GithubReleasePayload {
  tag_name?: string;
  name?: string;
  html_url?: string;
  body?: string;
  published_at?: string;
  assets?: GithubReleaseAsset[];
}

/** 解析并比较 SemVer（支持带 v 前缀与预发布后缀）：a > b 返回 1，a < b 返回 -1，相等返回 0。 */
export function compareSemver(a: string, b: string): number {
  const parse = (raw: string) =>
    raw
      .trim()
      .replace(/^v/i, '')
      .split('-')[0]
      .split('.')
      .slice(0, 3)
      .map((part) => {
        const n = Number.parseInt(part, 10);
        return Number.isFinite(n) ? n : 0;
      });
  const pa = parse(a);
  const pb = parse(b);
  for (let i = 0; i < 3; i += 1) {
    const da = pa[i] ?? 0;
    const db = pb[i] ?? 0;
    if (da > db) return 1;
    if (da < db) return -1;
  }
  return 0;
}

export function detectPlatform(): 'android' | 'windows' {
  if (typeof navigator !== 'undefined' && /android/i.test(navigator.userAgent)) {
    return 'android';
  }
  return 'windows';
}

export function pickPlatformAsset(
  assets: GithubReleaseAsset[] | undefined,
  platform: 'android' | 'windows',
): { name: string; url: string } | null {
  if (!Array.isArray(assets) || assets.length === 0) return null;
  const matcher =
    platform === 'android'
      ? (name: string) => name.toLowerCase().endsWith('.apk')
      : (name: string) => name.toLowerCase().endsWith('.exe') || name.toLowerCase().endsWith('.msi');
  const hit = assets.find((asset) => asset.name && asset.browser_download_url && matcher(asset.name));
  return hit && hit.name && hit.browser_download_url
    ? { name: hit.name, url: hit.browser_download_url }
    : null;
}

export async function checkGithubUpdate(
  currentVersion: string,
  platform: 'android' | 'windows' = detectPlatform(),
): Promise<UpdateCheckResult> {
  const headers = { Accept: 'application/vnd.github+json' };
  let response = await fetch(`https://api.github.com/repos/${GITHUB_REPO}/releases/latest`, { headers });
  let release: GithubReleasePayload | null = null;
  if (response.ok) {
    release = (await response.json()) as GithubReleasePayload;
  } else if (response.status === 404) {
    // 尚无正式最新标记时回退读取最近一条 Release（含 prerelease）
    response = await fetch(`https://api.github.com/repos/${GITHUB_REPO}/releases?per_page=1`, { headers });
    if (response.ok) {
      const list = (await response.json()) as GithubReleasePayload[];
      release = list[0] ?? null;
    } else {
      throw new Error(`GitHub 返回 ${response.status}`);
    }
  } else {
    throw new Error(`GitHub 返回 ${response.status}`);
  }

  if (!release) {
    return {
      hasUpdate: false,
      currentVersion,
      latestVersion: currentVersion,
      releaseUrl: RELEASES_PAGE_URL,
      downloadUrl: null,
      assetName: null,
      notes: '',
      publishedAt: null,
    };
  }

  const latestVersion = (release.tag_name || release.name || '').replace(/^v/i, '').trim() || currentVersion;
  const asset = pickPlatformAsset(release.assets, platform);
  const hasUpdate = compareSemver(latestVersion, currentVersion) > 0;

  return {
    hasUpdate,
    currentVersion,
    latestVersion,
    releaseUrl: release.html_url || RELEASES_PAGE_URL,
    downloadUrl: asset?.url ?? null,
    assetName: asset?.name ?? null,
    notes: (release.body || '').trim(),
    publishedAt: release.published_at ?? null,
  };
}
