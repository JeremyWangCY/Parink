export type VarPath = (string | number)[];

export interface VarLeaf {
  path: VarPath;
  key: string;
  group: string;
  value: unknown;
  /** MVU 常见格式 `[值, "说明"]`：展示为单值 + 辅助说明，写回时保留二元组结构。 */
  mvuDesc?: string;
  isMvuTuple: boolean;
}

export interface VarGroup {
  name: string;
  items: VarLeaf[];
}

export interface ParsedVariables {
  ok: boolean;
  root: Record<string, unknown> | null;
  groups: VarGroup[];
  totalCount: number;
}

function isPlainObject(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

/** 识别 MVU 约定二元组 `[基础值, "说明文案"]`（如 `[5, "当前灵力 0-5"]`）。 */
export function isMvuTuple(v: unknown): v is [string | number | boolean | null, string] {
  if (!Array.isArray(v) || v.length !== 2) return false;
  const [val, desc] = v;
  const valPrimitive =
    val === null || typeof val === 'string' || typeof val === 'number' || typeof val === 'boolean';
  return valPrimitive && typeof desc === 'string';
}

function walkNode(
  node: unknown,
  path: VarPath,
  groupName: string,
  bucket: Map<string, VarLeaf[]>,
) {
  if (!isPlainObject(node)) return;
  for (const [key, raw] of Object.entries(node)) {
    if (key.startsWith('$') && key !== '$meta') continue;
    if (key === '$meta') continue;
    const nextPath = [...path, key];
    if (isMvuTuple(raw)) {
      const list = bucket.get(groupName) ?? [];
      list.push({
        path: nextPath,
        key,
        group: groupName,
        value: raw[0],
        mvuDesc: raw[1],
        isMvuTuple: true,
      });
      bucket.set(groupName, list);
    } else if (isPlainObject(raw)) {
      const entries = Object.entries(raw).filter(([k]) => k !== '$meta');
      if (entries.length === 0) {
        const list = bucket.get(groupName) ?? [];
        list.push({ path: nextPath, key, group: groupName, value: '{}', isMvuTuple: false });
        bucket.set(groupName, list);
      } else {
        const subGroup = groupName === '基础状态' ? key : `${groupName} · ${key}`;
        walkNode(raw, nextPath, subGroup, bucket);
      }
    } else {
      const list = bucket.get(groupName) ?? [];
      list.push({
        path: nextPath,
        key,
        group: groupName,
        value: raw,
        isMvuTuple: false,
      });
      bucket.set(groupName, list);
    }
  }
}

/**
 * 将楼层变量 JSON 解析为分组卡片列表。
 * 自动展开 `stat_data` 根节点（同时保留 `local`/`message` 分组，若存在）。
 */
export function parseVariablesJson(rawText: string): ParsedVariables {
  const trimmed = rawText.trim();
  if (!trimmed) return { ok: true, root: {}, groups: [], totalCount: 0 };
  let parsed: unknown;
  try {
    parsed = JSON.parse(trimmed);
  } catch {
    return { ok: false, root: null, groups: [], totalCount: 0 };
  }
  if (!isPlainObject(parsed)) {
    return { ok: false, root: null, groups: [], totalCount: 0 };
  }

  const bucket = new Map<string, VarLeaf[]>();
  if (isPlainObject(parsed.stat_data)) {
    walkNode(parsed.stat_data, ['stat_data'], '基础状态', bucket);
    for (const [k, v] of Object.entries(parsed)) {
      if (k === 'stat_data' || k === '$meta') continue;
      if (isPlainObject(v)) {
        walkNode(v, [k], k === 'local' ? '本地变量' : k === 'message' ? '楼层变量' : k, bucket);
      }
    }
  } else {
    walkNode(parsed, [], '基础状态', bucket);
  }

  const groups: VarGroup[] = [];
  let totalCount = 0;
  for (const [name, items] of bucket.entries()) {
    if (items.length === 0) continue;
    groups.push({ name, items });
    totalCount += items.length;
  }
  return { ok: true, root: parsed, groups, totalCount };
}

/** 按路径不可变写入新值；若原节点为 MVU `[值, 说明]` 二元组，自动保留说明文案。 */
export function setVariableAtPath(
  rawText: string,
  path: VarPath,
  nextValue: unknown,
  preserveMvuTuple: boolean,
): string {
  const parsed = JSON.parse(rawText) as Record<string, unknown>;
  const clone = structuredClone(parsed) as Record<string, unknown>;
  let cursor: unknown = clone;
  for (let i = 0; i < path.length - 1; i++) {
    const seg = path[i];
    if (isPlainObject(cursor) && typeof seg === 'string') {
      cursor = cursor[seg];
    } else if (Array.isArray(cursor) && typeof seg === 'number') {
      cursor = cursor[seg];
    } else {
      return rawText;
    }
  }
  const lastKey = path[path.length - 1];
  if (isPlainObject(cursor) && typeof lastKey === 'string') {
    const existing = cursor[lastKey];
    if (preserveMvuTuple && isMvuTuple(existing)) {
      cursor[lastKey] = [nextValue, existing[1]];
    } else {
      cursor[lastKey] = nextValue;
    }
  }
  return JSON.stringify(clone, null, 2);
}

export function pathKey(path: VarPath): string {
  return path.join('.');
}

export function valueAtPath(root: Record<string, unknown> | null, path: VarPath): unknown {
  if (!root) return undefined;
  let cursor: unknown = root;
  for (const seg of path) {
    if (isPlainObject(cursor) && typeof seg === 'string') cursor = cursor[seg];
    else if (Array.isArray(cursor) && typeof seg === 'number') cursor = cursor[seg];
    else return undefined;
  }
  return isMvuTuple(cursor) ? cursor[0] : cursor;
}
