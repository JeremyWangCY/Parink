export const COC_BASE_ATTRS = ['力量', '敏捷', '体质', '智力', '感知', '魅力'] as const;

export interface AttrPair {
  key: string;
  value: string;
}

/** 解析 `"力量:55; 敏捷:31; ..."`（兼容分号、逗号、斜杠、换行及空格分隔的 `键:值`）。 */
export function parseAttrPairs(raw: string): AttrPair[] {
  if (!raw || !raw.trim()) return [];
  const normalized = raw.replace(/\s+(?=[^\s:：;；,，/|\n]+[:：])/g, '; ');
  return normalized
    .split(/[;；,，/|\n]+/)
    .map((part) => part.trim())
    .filter(Boolean)
    .map((part) => {
      const idx = part.search(/[:：]/);
      if (idx < 0) return { key: part, value: '' };
      return {
        key: part.slice(0, idx).trim(),
        value: part.slice(idx + 1).trim(),
      };
    })
    .filter((pair) => pair.key.length > 0);
}

/** 返回固定六维（按力量→敏捷→体质→智力→感知→魅力顺序）+ 可能存在的额外项。 */
export function parseBaseAttributes(raw: string): AttrPair[] {
  const parsed = parseAttrPairs(raw);
  const byKey = new Map(parsed.map((p) => [p.key, p.value]));
  const result: AttrPair[] = COC_BASE_ATTRS.map((key) => ({
    key,
    value: byKey.get(key) ?? '',
  }));
  const baseSet = new Set<string>(COC_BASE_ATTRS);
  for (const pair of parsed) {
    if (!baseSet.has(pair.key)) result.push(pair);
  }
  return result;
}

/** 序列化回标准模板格式：`"力量:55; 敏捷:31; ..."`。 */
export function formatAttrPairs(pairs: AttrPair[]): string {
  return pairs
    .filter((p) => p.key.trim() && p.value.trim() !== '')
    .map((p) => `${p.key.trim()}:${p.value.trim()}`)
    .join('; ');
}

/** 对齐 `core/assets/sheets/default.json` 属性标尺：5-14 缺失 | 15-41 弱项 | 42-59 平均 | 60-77 精英 | 78-86 极限 | 87-95 破格。 */
export function attrTierLabel(rawValue: string): string {
  const n = Number(rawValue);
  if (!Number.isFinite(n) || rawValue.trim() === '') return '';
  if (n <= 14) return '缺失';
  if (n <= 41) return '弱项';
  if (n <= 59) return '平均';
  if (n <= 77) return '精英';
  if (n <= 86) return '极限';
  return '破格';
}

/**
 * 识别「键:值」型短字段（如 `人际关系` 的 `沈砚:旧识兼债主`、`持有物品` 的 `黄铜怀表:1`），
 * 返回可逐项编辑的键值对；时刻（16:30）、日期或含换行的长文本一律判为非键值字段。
 */
export function parsePairField(raw: string): AttrPair[] | null {
  const text = (raw ?? '').trim();
  if (!text || text.includes('\n')) return null;
  const parts = text.split(/[;；]+/).map((part) => part.trim()).filter(Boolean);
  if (parts.length === 0) return null;
  const pairs: AttrPair[] = [];
  for (const part of parts) {
    const idx = part.search(/[:：]/);
    if (idx <= 0 || idx > 24) return null;
    const key = part.slice(0, idx).trim();
    const value = part.slice(idx + 1).trim();
    if (!key || !value) return null;
    if (/^\d/.test(key)) return null;
    if (/^\d{1,4}[-/]\d{1,2}[-/]\d{1,2}/.test(part)) return null;
    pairs.push({ key, value });
  }
  return pairs;
}
