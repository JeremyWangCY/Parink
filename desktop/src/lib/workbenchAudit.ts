import type { WorldEntry } from '../types';

export interface AuditCheck {
  id: string;
  label: string;
  status: 'pass' | 'warn';
  detail?: string;
}

const CONSTANT_CHARS_WARN = 1800;
const USER_HIJACK_RE = /(?:你(?:说|回答|点头|摇头|笑了笑|转身|接过|沉默了|开口道)|\{\{user\}\}\s*(?:说|点头|转身|接过))/;
const OOC_LEAK_RE = /(?:素材未给|素材未载明|素材未提及|留待剧情展开|由剧情决定|待剧情补充)/;

/** 对世界书条目列表做程序级体检：常驻预算、空关键词、单字过宽关键词、次关键词精确触发。 */
export function auditExternalWorldbook(entries: WorldEntry[]): AuditCheck[] {
  const checks: AuditCheck[] = [];
  const constantEntries = entries.filter((e) => e.constant);
  const triggerEntries = entries.filter((e) => !e.constant);
  const constantChars = constantEntries.reduce((sum, e) => sum + e.content.trim().length, 0);

  checks.push({
    id: 'constant_budget',
    label: `常驻 ${constantEntries.length} 条 · ${constantChars} 字`,
    status: constantEntries.length >= 1 && constantChars <= CONSTANT_CHARS_WARN ? 'pass' : 'warn',
    detail: constantEntries.length === 0
      ? '建议保留 1 条精炼常驻总览'
      : constantChars > CONSTANT_CHARS_WARN
        ? `常驻超过 ${CONSTANT_CHARS_WARN} 字，建议精简或拆为按需触发`
        : undefined,
  });

  const missingKeys = triggerEntries.filter((e) => e.keys.filter((k) => k.trim()).length === 0);
  checks.push({
    id: 'trigger_keys',
    label: missingKeys.length === 0 ? `触发条目关键词齐全` : `${missingKeys.length} 条缺少主关键词`,
    status: missingKeys.length === 0 ? 'pass' : 'warn',
    detail: missingKeys.length > 0 ? missingKeys.map((e) => e.comment).join('、') : undefined,
  });

  const broadKeys: string[] = [];
  for (const entry of triggerEntries) {
    for (const key of entry.keys) {
      const k = key.trim();
      if (k.length === 1) broadKeys.push(`${entry.comment}(${k})`);
    }
  }
  checks.push({
    id: 'broad_keys',
    label: broadKeys.length === 0 ? '无单字泛化关键词' : `${broadKeys.length} 处单字关键词易误触`,
    status: broadKeys.length === 0 ? 'pass' : 'warn',
    detail: broadKeys.length > 0 ? broadKeys.slice(0, 4).join('、') : undefined,
  });

  const oocLeaks = entries.filter((e) => OOC_LEAK_RE.test(e.content));
  if (oocLeaks.length > 0) {
    checks.push({
      id: 'ooc_leak',
      label: `${oocLeaks.length} 条含元文本备注`,
      status: 'warn',
      detail: oocLeaks.map((e) => e.comment).join('、'),
    });
  }

  const selectiveCount = triggerEntries.filter((e) => e.selective && e.secondaryKeys.length > 0).length;
  if (triggerEntries.length >= 3 && selectiveCount === triggerEntries.length) {
    checks.push({
      id: 'selective_overuse',
      label: '全部触发条均开次词（易漏触）',
      status: 'warn',
      detail: '专有名词条目建议关闭次关键词',
    });
  } else if (selectiveCount > 0) {
    checks.push({
      id: 'selective_guard',
      label: `${selectiveCount} 条启用次关键词防误触`,
      status: 'pass',
    });
  }

  return checks;
}

/** 对新建角色卡草案做程序级 First Playable 体检：核心四项、开场白充实度与防抢话、内置世界书体检。 */
export function auditExternalCard(
  cardRaw: Record<string, unknown> | null | undefined,
  entries: WorldEntry[],
): AuditCheck[] {
  const data = (cardRaw?.data ?? {}) as Record<string, unknown>;
  const str = (key: string) => String(data[key] ?? '').trim();
  const missing: string[] = [];
  if (!str('description')) missing.push('设定');
  if (!str('personality')) missing.push('性格');
  if (!str('scenario')) missing.push('舞台');
  if (!str('first_mes')) missing.push('开场白');

  const checks: AuditCheck[] = [
    {
      id: 'card_fields',
      label: missing.length === 0 ? '核心四项齐全' : `缺少：${missing.join(' / ')}`,
      status: missing.length === 0 ? 'pass' : 'warn',
    },
  ];

  const firstMes = str('first_mes');
  const hijacked = USER_HIJACK_RE.test(firstMes);
  checks.push({
    id: 'first_playable',
    label: !firstMes
      ? '缺少开场白'
      : hijacked
        ? '开场白疑似替玩家抢话'
        : firstMes.length < 80
          ? `开场白偏短（${firstMes.length} 字）`
          : `开场白 ${firstMes.length} 字 · 未抢话`,
    status: firstMes.length >= 80 && !hijacked ? 'pass' : 'warn',
  });

  if (entries.length > 0) {
    checks.push(...auditExternalWorldbook(entries));
  }
  return checks;
}
