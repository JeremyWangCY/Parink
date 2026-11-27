import { open as pickFile } from '@tauri-apps/plugin-dialog';
import { api } from './api';
import { parseImportedWorldbookJson } from './worldbook';

export type DetectedAssetKind =
  | 'card'
  | 'worldbook'
  | 'preset'
  | 'sheets'
  | 'chat'
  | 'plugin'
  | 'unknown';

export interface SmartImportItemResult {
  name: string;
  kind: DetectedAssetKind;
  ok: boolean;
  detail: string;
}

export interface SmartImportReport {
  items: SmartImportItemResult[];
  summary: string;
}

export function detectKindFromExtensionAndJson(fileName: string, parsedJson?: unknown): DetectedAssetKind {
  const lower = fileName.trim().toLowerCase();
  if (lower.endsWith('.png') || lower.endsWith('.charx')) return 'card';
  if (lower.endsWith('.jsonl')) return 'chat';
  if (lower.endsWith('.js')) return 'plugin';
  if (lower.endsWith('.json') && parsedJson && typeof parsedJson === 'object') {
    if (Array.isArray(parsedJson)) {
      const first = parsedJson[0] as Record<string, unknown> | undefined;
      if (first && typeof first.ddl === 'string' && typeof first.name === 'string') return 'sheets';
      if (first && ('content' in first || 'keys' in first || 'key' in first)) return 'worldbook';
      return 'unknown';
    }
    const obj = parsedJson as Record<string, unknown>;
    if (typeof obj.spec === 'string' && obj.spec.toLowerCase().includes('chara_card')) return 'card';
    if (obj.data && typeof obj.data === 'object' && 'first_mes' in (obj.data as Record<string, unknown>)) return 'card';
    if ('first_mes' in obj || 'personality' in obj || 'mes_example' in obj) return 'card';
    if (Array.isArray(obj.prompts) || Array.isArray(obj.prompt_order)) return 'preset';
    if (obj.entries && (typeof obj.entries === 'object' || Array.isArray(obj.entries))) return 'worldbook';
    if (Array.isArray(obj.sheets) || Array.isArray(obj.tables)) return 'sheets';
  }
  return 'unknown';
}

function baseName(path: string): string {
  const parts = path.split(/[\\/]/);
  return parts[parts.length - 1] || path;
}

function stripExt(name: string): string {
  return name.replace(/\.[^.]+$/, '') || name;
}

function formatSummary(items: SmartImportItemResult[]): string {
  const okCount = items.filter((i) => i.ok).length;
  const failCount = items.length - okCount;
  if (items.length === 1) {
    const only = items[0];
    return only.ok ? only.detail : `导入失败：${only.detail}`;
  }
  return failCount === 0
    ? `成功导入 ${okCount} 个文件`
    : `导入完成：成功 ${okCount} 个，失败 ${failCount} 个`;
}

/**
 * 统一智能导入（Tauri 桌面/移动端多选文件对话框）：
 * 自动识别 PNG/JSON/CHARX 角色卡、世界书、预设、表格模板、.jsonl 聊天记录与 .js 插件。
 */
export async function pickAndSmartImport(options?: {
  activeCardId?: string | null;
  onPluginPreview?: (preview: import('../types').PluginSourcePreview) => Promise<boolean>;
}): Promise<SmartImportReport | null> {
  const picked = await pickFile({
    multiple: true,
    filters: [
      {
        name: '全部支持的资产',
        extensions: ['png', 'json', 'charx', 'jsonl', 'js'],
      },
    ],
  });
  if (!picked) return null;
  const paths = Array.isArray(picked) ? picked : [picked];
  if (paths.length === 0) return null;

  const items: SmartImportItemResult[] = [];
  for (const path of paths) {
    const name = baseName(path);
    const lower = name.toLowerCase();
    try {
      if (lower.endsWith('.png') || lower.endsWith('.charx')) {
        const card = await api.importCardFile(path);
        items.push({ name, kind: 'card', ok: true, detail: `已导入角色卡「${card.name}」` });
      } else if (lower.endsWith('.js')) {
        const preview = await api.inspectPluginFile(path);
        const allow = options?.onPluginPreview ? await options.onPluginPreview(preview) : true;
        if (!allow) {
          items.push({ name, kind: 'plugin', ok: false, detail: '已取消安装插件' });
        } else {
          await api.savePlugin(preview.id, { source: preview.source, enabled: true });
          items.push({ name, kind: 'plugin', ok: true, detail: `已安装插件「${preview.name}」` });
        }
      } else if (lower.endsWith('.jsonl')) {
        if (!options?.activeCardId) {
          items.push({ name, kind: 'chat', ok: false, detail: '导入聊天记录前请先选中一张角色卡' });
        } else {
          const chat = await api.importChat(options.activeCardId, path);
          items.push({ name, kind: 'chat', ok: true, detail: `已导入对话「${chat.title}」` });
        }
      } else if (lower.endsWith('.json')) {
        // 先尝试按角色卡/预设/表格的顺序精准探测，失败回退
        try {
          const card = await api.importCardFile(path);
          items.push({ name, kind: 'card', ok: true, detail: `已导入角色卡「${card.name}」` });
          continue;
        } catch { /* 不是角色卡 */ }
        try {
          const preset = await api.importPresetFile(path);
          items.push({ name, kind: 'preset', ok: true, detail: `已导入预设「${preset.name}」` });
          continue;
        } catch { /* 不是预设 */ }
        try {
          const sheets = await api.importSheetsFile(path);
          items.push({ name, kind: 'sheets', ok: true, detail: `已导入表格模板「${sheets.name}」` });
          continue;
        } catch { /* 不是表格 */ }
        items.push({ name, kind: 'unknown', ok: false, detail: '无法识别该 JSON 文件类型（世界书请在世界书页导入）' });
      } else {
        items.push({ name, kind: 'unknown', ok: false, detail: '不支持的文件格式' });
      }
    } catch (err) {
      items.push({ name, kind: 'unknown', ok: false, detail: String(err) });
    }
  }
  return { items, summary: formatSummary(items) };
}

/**
 * 浏览器 File 对象智能导入（用于世界书 JSON 等前端直接读取文本的场景）。
 */
export async function importWebFiles(files: FileList | File[]): Promise<SmartImportReport> {
  const list = Array.from(files);
  const items: SmartImportItemResult[] = [];
  for (const file of list) {
    const name = file.name;
    try {
      const text = await file.text();
      if (name.toLowerCase().endsWith('.js')) {
        const header = text.match(/^[\s]*\/\*@(?:parink|gorp)\s*([\s\S]*?)\*\//);
        const manifest = header ? (JSON.parse(header[1]) as { id?: string; name?: string }) : null;
        if (!manifest?.id) throw new Error('插件文件缺少 /*@parink { ... } */ 清单');
        await api.savePlugin(manifest.id, { source: text, enabled: true });
        items.push({ name, kind: 'plugin', ok: true, detail: `已安装插件「${manifest.name || manifest.id}」` });
        continue;
      }
      const parsed = JSON.parse(text) as unknown;
      const kind = detectKindFromExtensionAndJson(name, parsed);
      if (kind === 'worldbook') {
        const parsedBook = parseImportedWorldbookJson(text, stripExt(name));
        await api.writeWorldbook(parsedBook.name, parsedBook.entries);
        items.push({ name, kind: 'worldbook', ok: true, detail: `已导入世界书「${parsedBook.name}」（${parsedBook.entries.length} 条）` });
      } else {
        items.push({ name, kind, ok: false, detail: `检测到类型 ${kind}，请通过系统文件选择器导入` });
      }
    } catch (err) {
      items.push({ name, kind: 'unknown', ok: false, detail: String(err) });
    }
  }
  return { items, summary: formatSummary(items) };
}
